package ai.core.tool.registry;

import ai.core.agent.ExecutionContext;
import ai.core.llm.domain.Tool;
import ai.core.tool.ToolCall;
import ai.core.tool.mcp.McpToolProvider;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.SequencedMap;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

/**
 * Central tool registry — the single source of truth for which tools exist
 * and how they are dispatched.
 *
 * @author Lim Chen
 */
public class ToolRegistry {
    private static final Logger LOGGER = LoggerFactory.getLogger(ToolRegistry.class);

    private static Iterable<Map.Entry<String, ToolCall>> orderedEntries(Map<String, ToolCall> toolMap) {
        if (toolMap.size() <= 1 || toolMap instanceof SequencedMap) {
            return toolMap.entrySet();
        }
        return toolMap.entrySet().stream()
                .sorted(Map.Entry.comparingByKey())
                .toList();
    }

    private final Map<String, ToolProvider> providers = new ConcurrentHashMap<>();
    private final Map<String, Map<String, ToolCall>> providerCache = new ConcurrentHashMap<>();
    private volatile Set<String> excludedToolNames = Set.of();
    private volatile Set<String> allowedToolNames;
    private volatile ToolMaterialization latest;

    /**
     * Restricts every later materialization to the named tools (default deny). A null argument
     * removes the restriction; an empty set allows nothing. Names are matched case-insensitively;
     * the filter also covers providers registered after this call and does not propagate to other registries.
     */
    public void restrictTo(Set<String> toolNames) {
        if (toolNames == null) {
            this.allowedToolNames = null;
            return;
        }
        this.allowedToolNames = toolNames.stream()
                .filter(Objects::nonNull)
                .map(name -> name.trim().toLowerCase(Locale.ROOT))
                .filter(name -> !name.isEmpty())
                .collect(Collectors.toUnmodifiableSet());
        LOGGER.debug("restricted tools, names={}", allowedToolNames);
    }

    public Set<String> allowedToolNames() {
        return allowedToolNames;
    }

    /**
     * Hides the named tools from every materialization, including providers registered later and
     * registries derived from this one. Names are matched case-insensitively.
     */
    public void excludeTools(Set<String> toolNames) {
        this.excludedToolNames = toolNames == null ? Set.of() : toolNames.stream()
                .filter(Objects::nonNull)
                .map(name -> name.trim().toLowerCase(Locale.ROOT))
                .filter(name -> !name.isEmpty())
                .collect(Collectors.toUnmodifiableSet());
        LOGGER.debug("excluded tools, names={}", excludedToolNames);
    }

    public Set<String> excludedToolNames() {
        return excludedToolNames;
    }

    public void registerProvider(ToolProvider provider) {
        if (provider == null) {
            LOGGER.debug("null provider");
            return;
        }
        var previous = providers.put(provider.id(), provider);
        providerCache.remove(provider.id());
        if (previous != null) {
            LOGGER.info("replaced provider, id={}", provider.id());
        } else {
            LOGGER.info("registered provider, id={}", provider.id());
        }
    }

    public List<ToolCall> getToolCalls() {
        return List.copyOf(materialize().getDispatchMap().values());
    }

    /** The tools of the last materialization, which is what the model chose from. Unlike {@link #getToolCalls} this asks no MCP server. */
    public List<ToolCall> latestToolCalls() {
        var known = latest;
        return known == null ? getToolCalls() : List.copyOf(known.getDispatchMap().values());
    }

    public void unregisterProvider(String providerId) {
        providers.remove(providerId);
        providerCache.remove(providerId);
        LOGGER.info("unregistered provider, id={}", providerId);
    }

    public void invalidateCache(String providerId) {
        providerCache.remove(providerId);
        LOGGER.debug("invalidated cache, id={}", providerId);
    }

    public ToolMaterialization materialize() {
        return materialize(null);
    }

    public ToolMaterialization materialize(ExecutionContext context) {
        var collected = collectTools();
        var definitions = new ArrayList<Tool>();
        var dispatchMap = new LinkedHashMap<String, ToolCall>();

        for (var entry : collected.tools.entrySet()) {
            var tool = entry.getValue();
            if (tool.getExposure() == ToolExposure.DIRECT) {
                definitions.add(tool.toTool(context));
            }
            dispatchMap.put(entry.getKey(), tool);
        }
        LOGGER.debug("materialized {} definitions from {} tools", definitions.size(), collected.tools.size());
        var materialization = new ToolMaterialization(definitions, dispatchMap, collected.toolProviderIndex);
        latest = materialization;
        return materialization;
    }

    private CollectResult collectTools() {
        var sorted = providers.values().stream()
                .sorted(Comparator.comparingInt(ToolProvider::priority).thenComparing(ToolProvider::id))
                .toList();
        var tools = new LinkedHashMap<String, ToolCall>();
        var toolProviderIndex = new LinkedHashMap<String, String>();
        // Two phases: every non-MCP provider registers first, so an MCP server can never shadow a
        // builtin/user tool and inherit its pre-approved permission rules.
        collectPhase(sorted, false, tools, toolProviderIndex);
        collectPhase(sorted, true, tools, toolProviderIndex);
        return new CollectResult(tools, toolProviderIndex);
    }

    private void collectPhase(List<ToolProvider> sorted, boolean mcpPhase,
                              Map<String, ToolCall> tools, Map<String, String> toolProviderIndex) {
        for (var provider : sorted) {
            if (isMcpProvider(provider) != mcpPhase) continue;
            try {
                var toolMap = resolveToolMap(provider);
                for (var entry : orderedEntries(toolMap)) {
                    var name = entry.getKey();
                    if (isExcluded(name) || !isAllowed(name)) {
                        continue;
                    }
                    if (tools.putIfAbsent(name, entry.getValue()) == null) {
                        toolProviderIndex.put(name, provider.id());
                    }
                }
            } catch (Exception e) {
                LOGGER.warn("provider {} failed, skipping, id={}", provider.getClass().getSimpleName(), provider.id(), e);
            }
        }
    }

    private boolean isMcpProvider(ToolProvider provider) {
        return provider instanceof McpToolProvider;
    }

    private Map<String, ToolCall> resolveToolMap(ToolProvider provider) {
        var policy = provider.refreshPolicy();
        if (policy == ToolProvider.RefreshPolicy.ONCE) {
            return providerCache.computeIfAbsent(provider.id(), k -> provider.provide());
        }
        if (policy == ToolProvider.RefreshPolicy.MANUAL) {
            return providerCache.computeIfAbsent(provider.id(), k -> provider.provide());
        }
        if (policy == ToolProvider.RefreshPolicy.ONCE_NON_EMPTY) {
            var cached = providerCache.get(provider.id());
            if (cached != null) return cached;
            var provided = provider.provide();
            if (!provided.isEmpty()) providerCache.put(provider.id(), provided);
            return provided;
        }
        return provider.provide();
    }

    private boolean isExcluded(String toolName) {
        return !excludedToolNames.isEmpty() && excludedToolNames.contains(toolName.toLowerCase(Locale.ROOT));
    }

    private boolean isAllowed(String toolName) {
        var allowed = allowedToolNames;
        return allowed == null || allowed.contains(toolName.toLowerCase(Locale.ROOT));
    }

    public ToolProvider getProvider(String providerId) {
        return providers.get(providerId);
    }

    public Map<String, ToolProvider> providers() {
        return Map.copyOf(providers);
    }

    private record CollectResult(Map<String, ToolCall> tools, Map<String, String> toolProviderIndex) { }
}
