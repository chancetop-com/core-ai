package ai.core.tool.tools;

import ai.core.tool.ToolCall;
import ai.core.tool.ToolCallParameter;
import ai.core.tool.ToolCallParameterType;
import ai.core.tool.ToolCallResult;
import ai.core.tool.ToolSearchScorer;
import ai.core.tool.mcp.McpToolCall;
import ai.core.tool.registry.ToolExposure;
import ai.core.tool.registry.ToolRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Progressive tool disclosure tool that lets an agent search and activate deferred tools on demand
 * while keeping its own tool definition static for prompt-cache stability.
 *
 * @author stephen
 */
public class ToolActivationTool extends ToolCall {
    public static final String TOOL_NAME = "activate_tools";
    static final int CATALOG_MODE_THRESHOLD = 30;
    private static final Logger LOGGER = LoggerFactory.getLogger(ToolActivationTool.class);
    private static final int MAX_DESC_LENGTH = 100;
    private static final int MAX_SEARCH_RESULTS = 20;
    private static final String SEARCH_MODE_DESC = """
            Search and activate additional tools. A large number of tools are available but not shown.
            
            Usage:
            1. Search: activate_tools(query="database connection") — find tools by keyword
            2. Activate: activate_tools(tool_names=["tool_a", "tool_b"]) — make tools available
            
            Search first, then activate the tools you need from the search results.""";

    public static Builder builder() {
        return new Builder();
    }

    public static boolean isDiscoverableTool(ToolCall tool) {
        if (tool == null || tool.getExposure() == ToolExposure.HIDDEN) {
            return false;
        }
        return tool.isDiscoverable() || tool.getExposure() == ToolExposure.DEFERRED;
    }

    static String buildCatalogDescription(List<ToolCall> discoverableTools) {
        var sorted = discoverableTools.stream()
                .sorted(Comparator.comparing(ToolCall::getName, Comparator.nullsLast(String::compareTo)))
                .toList();
        var sb = new StringBuilder(256);
        sb.append("""
                Activate additional tools to make them available for use.
                Call this with the names of tools you need, then you can use them in your next response.
                
                Tool Catalog:
                """);
        for (var tool : sorted) {
            sb.append("- ").append(tool.getName()).append(": ").append(truncateDesc(tool.getDescription())).append('\n');
        }
        return sb.toString();
    }

    private static boolean isInactive(ToolCall tool) {
        if (tool.getExposure() == ToolExposure.DEFERRED) {
            return true;
        }
        return tool.isDiscoverable() && !tool.isLlmVisible();
    }

    private static boolean isInactiveDiscoverable(ToolCall tool) {
        return isDiscoverableTool(tool) && isInactive(tool);
    }

    private static String serverNameOf(ToolCall tool) {
        return tool instanceof McpToolCall mcp ? mcp.getServerLabel() : null;
    }

    private static String truncateDesc(String desc) {
        if (desc != null && desc.length() > MAX_DESC_LENGTH) {
            return desc.substring(0, MAX_DESC_LENGTH - 3) + "...";
        }
        return desc;
    }

    private List<ToolCall> allToolCalls;
    private ToolRegistry toolRegistry;
    private final Set<String> activatedToolNames = ConcurrentHashMap.newKeySet();

    @Override
    public ToolCallResult execute(String arguments) {
        try {
            var argsMap = parseArguments(arguments);
            @SuppressWarnings("unchecked")
            var toolNames = (List<String>) argsMap.get("tool_names");
            var query = getStringValue(argsMap, "query");

            if (query != null && !query.isBlank()) {
                return executeSearch(query);
            }
            if (toolNames != null && !toolNames.isEmpty()) {
                return executeActivate(toolNames);
            }
            return ToolCallResult.failed("Provide either 'query' to search or 'tool_names' to activate");
        } catch (Exception e) {
            return ToolCallResult.failed("Failed: " + e.getMessage(), e);
        }
    }

    private List<ToolCall> resolveTools() {
        if (toolRegistry != null) {
            return toolRegistry.latestToolCalls();
        }
        return allToolCalls != null ? allToolCalls : List.of();
    }

    private ToolCallResult executeSearch(String query) {
        var matches = resolveTools().stream()
                .filter(ToolActivationTool::isInactiveDiscoverable)
                .map(tool -> new ToolSearchHit(tool, ToolSearchScorer.match(tool.getName(), tool.getDescription(), serverNameOf(tool), query)))
                .filter(hit -> hit.match().anyTokenHit())
                .sorted(Comparator.comparingInt((ToolSearchHit hit) -> hit.match().score()).reversed()
                        .thenComparing(hit -> hit.tool().getName(), Comparator.nullsLast(String::compareTo)))
                .limit(MAX_SEARCH_RESULTS)
                .toList();

        if (matches.isEmpty()) {
            return ToolCallResult.completed("No tools found matching: " + query);
        }

        var sb = new StringBuilder(256);
        sb.append("Found ").append(matches.size()).append(" tools:\n");
        for (var hit : matches) {
            var tool = hit.tool();
            sb.append("- ").append(tool.getName()).append(": ").append(truncateDesc(tool.getDescription())).append('\n');
        }
        sb.append("\nCall activate_tools with tool_names to activate the ones you need.");

        LOGGER.debug("activate_tools search query='{}', found={}", query, matches.size());
        return ToolCallResult.completed(sb.toString());
    }

    private ToolCallResult executeActivate(List<String> toolNames) {
        var tools = resolveTools();
        var activated = new ArrayList<String>();
        var alreadyActive = new ArrayList<String>();
        var notFound = new ArrayList<String>();

        for (var requestedName : toolNames) {
            if (requestedName == null || requestedName.isBlank()) {
                continue;
            }
            var matched = findManagedTool(tools, requestedName);
            if (matched == null) {
                notFound.add(requestedName);
            } else if (isInactive(matched)) {
                matched.setExposure(ToolExposure.DIRECT);
                matched.setLlmVisible(Boolean.TRUE);
                activatedToolNames.add(matched.getName().toLowerCase(Locale.ROOT));
                activated.add(matched.getName());
            } else if (!activated.contains(matched.getName()) && !alreadyActive.contains(matched.getName())) {
                alreadyActive.add(matched.getName());
            }
        }

        if (activated.isEmpty() && alreadyActive.isEmpty() && notFound.isEmpty()) {
            return ToolCallResult.failed("Provide either 'query' to search or 'tool_names' to activate");
        }

        var sb = new StringBuilder(128);
        if (!activated.isEmpty()) {
            sb.append("Activated tools: ").append(String.join(", ", activated))
                    .append(". These tools are now available for you to use.");
        }
        if (!alreadyActive.isEmpty()) {
            if (!sb.isEmpty()) sb.append('\n');
            sb.append("Already active: ").append(String.join(", ", alreadyActive)).append('.');
        }
        if (!notFound.isEmpty()) {
            if (!sb.isEmpty()) sb.append('\n');
            sb.append("Tools not found: ").append(String.join(", ", notFound));
        }

        LOGGER.debug("activate_tools activated={}, alreadyActive={}, notFound={}", activated, alreadyActive, notFound);
        return ToolCallResult.completed(sb.toString());
    }

    private ToolCall findManagedTool(List<ToolCall> tools, String requestedName) {
        for (var tool : tools) {
            if (tool.getName() == null || !tool.getName().equalsIgnoreCase(requestedName)) {
                continue;
            }
            if (isDiscoverableTool(tool) || activatedToolNames.contains(tool.getName().toLowerCase(Locale.ROOT))) {
                return tool;
            }
        }
        return null;
    }

    public static class Builder extends ToolCall.Builder<Builder, ToolActivationTool> {
        private List<ToolCall> allToolCalls;
        private ToolRegistry toolRegistry;

        public Builder allToolCalls(List<ToolCall> allToolCalls) {
            this.allToolCalls = allToolCalls;
            return this;
        }

        public Builder toolRegistry(ToolRegistry toolRegistry) {
            this.toolRegistry = toolRegistry;
            return this;
        }

        @Override
        protected Builder self() {
            return this;
        }

        public ToolActivationTool build() {
            var initialTools = resolveInitialTools();
            var discoverableTools = initialTools.stream()
                    .filter(ToolActivationTool::isDiscoverableTool)
                    .toList();
            var isSearchMode = discoverableTools.size() > CATALOG_MODE_THRESHOLD;

            this.name(TOOL_NAME);
            this.description(isSearchMode ? SEARCH_MODE_DESC : buildCatalogDescription(discoverableTools));

            var params = new ArrayList<ToolCallParameter>();
            params.add(ToolCallParameter.builder()
                    .name("tool_names")
                    .description("List of tool names to activate")
                    .type(ToolCallParameterType.LIST)
                    .itemType(String.class)
                    .build());
            if (isSearchMode) {
                params.add(ToolCallParameter.builder()
                        .name("query")
                        .description("Search keyword to find tools by name, server, or description")
                        .classType(String.class)
                        .build());
            }
            this.parameters(params);

            var tool = new ToolActivationTool();
            build(tool);
            tool.allToolCalls = this.allToolCalls;
            tool.toolRegistry = this.toolRegistry;
            return tool;
        }

        private List<ToolCall> resolveInitialTools() {
            if (allToolCalls != null) {
                return allToolCalls;
            }
            if (toolRegistry != null) {
                return toolRegistry.getToolCalls();
            }
            throw new IllegalStateException("Either toolRegistry or allToolCalls is required");
        }
    }

    private record ToolSearchHit(ToolCall tool, ToolSearchScorer.Match match) {
    }
}
