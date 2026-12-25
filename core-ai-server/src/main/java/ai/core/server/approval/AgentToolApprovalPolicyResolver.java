package ai.core.server.approval;

import ai.core.llm.domain.FunctionCall;
import ai.core.server.domain.ToolRef;
import ai.core.server.domain.ToolRegistryEntry;
import ai.core.server.domain.ToolSourceType;
import ai.core.server.tool.InternalApiToolLoader;
import ai.core.server.tool.McpRefKeys;
import ai.core.tool.ToolCall;
import ai.core.tool.approval.ToolApprovalMode;
import ai.core.tool.approval.ToolApprovalPolicy;
import ai.core.tool.approval.ToolApprovalRule;
import ai.core.tool.mcp.McpToolCall;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Resolves agent {@link ToolRef} bindings into a runtime {@link ToolApprovalPolicy} with
 * Fail-Closed conflict resolution across API, MCP, Builtin, and LLM_CALL tools.
 *
 * @author Stephen
 */
public final class AgentToolApprovalPolicyResolver {
    public static ToolApprovalPolicy resolve(List<ToolRef> toolRefs, List<ToolRegistryEntry> registryEntries) {
        if (toolRefs == null || toolRefs.isEmpty()) return ToolApprovalPolicy.AUTO_ALL;
        var toolMap = indexEntries(registryEntries);
        return resolve(toolRefs, toolMap);
    }

    public static ToolApprovalPolicy resolve(List<ToolRef> toolRefs, Map<String, ToolRegistryEntry> toolEntries) {
        if (toolRefs == null || toolRefs.isEmpty()) return ToolApprovalPolicy.AUTO_ALL;
        var matchers = new ArrayList<CompiledMatcher>();
        for (var ref : toolRefs) {
            if (ref == null || ref.effectiveApprovalMode() != ToolApprovalMode.REQUIRE_APPROVAL) continue;
            var matcher = compileMatcher(ref, toolEntries);
            if (matcher != null) matchers.add(matcher);
        }
        if (matchers.isEmpty()) return ToolApprovalPolicy.AUTO_ALL;
        return new CompiledPolicy(List.copyOf(matchers));
    }

    private static Map<String, ToolRegistryEntry> indexEntries(List<ToolRegistryEntry> entries) {
        if (entries == null || entries.isEmpty()) return Map.of();
        var map = HashMap.<String, ToolRegistryEntry>newHashMap(entries.size());
        for (var entry : entries) {
            if (entry != null && entry.id != null) map.put(entry.id, entry);
        }
        return map;
    }

    private static CompiledMatcher compileMatcher(ToolRef ref, Map<String, ToolRegistryEntry> toolEntries) {
        var rule = new ToolApprovalRule(
                ref.id,
                ref.approvalWaitTimeoutSeconds,
                ref.approvalTokenTtlSeconds,
                ApprovalWaitTimeoutAction.parseOrDefault(ref.onWaitTimeout).name(),
                ref.approvalGuideUrl
        );
        Set<String> allowedNames = ref.requireApprovalToolNames == null || ref.requireApprovalToolNames.isEmpty()
                ? null : Set.copyOf(new HashSet<>(ref.requireApprovalToolNames));
        var type = ref.type;
        if (type == null && ref.id != null) {
            var copy = ToolRef.of(ref.id, null, ref.source);
            copy.inferTypeFromId();
            type = copy.type;
        }
        if (type == ToolSourceType.API || ref.id != null && InternalApiToolLoader.isApiToolId(ref.id)) {
            return compileApiMatcher(ref, rule, allowedNames);
        }
        if (type == ToolSourceType.MCP || ref.id != null && (ref.id.startsWith("mcp-tool:") || ref.id.startsWith("config:"))) {
            return compileMcpMatcher(ref, toolEntries, rule, allowedNames);
        }
        if (type == ToolSourceType.BUILTIN) {
            return compileBuiltinMatcher(ref, rule, allowedNames);
        }
        if (type == ToolSourceType.LLM_CALL) {
            return new LlmCallMatcher(ref.id, rule);
        }
        return null;
    }

    private static CompiledMatcher compileApiMatcher(ToolRef ref, ToolApprovalRule rule, Set<String> allowedNames) {
        var id = ref.id;
        if (id != null && id.startsWith(InternalApiToolLoader.API_OPERATION_PREFIX)) {
            var parts = id.substring(InternalApiToolLoader.API_OPERATION_PREFIX.length()).split(":", 3);
            if (parts.length == 3) {
                var fnName = InternalApiToolLoader.functionCallName(parts[0], parts[1], parts[2]);
                return new ApiOperationMatcher(fnName, rule);
            }
        }
        if (id != null && id.startsWith(InternalApiToolLoader.API_SERVICE_PREFIX)) {
            var parts = id.substring(InternalApiToolLoader.API_SERVICE_PREFIX.length()).split(":", 2);
            if (parts.length == 2) {
                return new ApiServiceMatcher(parts[0] + "/" + parts[1], allowedNames, rule);
            }
        }
        if (id != null && id.startsWith(InternalApiToolLoader.API_APP_PREFIX)) {
            var app = id.substring(InternalApiToolLoader.API_APP_PREFIX.length());
            return new ApiAppMatcher(app + "/", allowedNames, rule);
        }
        if (ref.source != null && !ref.source.isBlank()) {
            return new ApiAppMatcher(ref.source + "/", allowedNames, rule);
        }
        return null;
    }

    private static CompiledMatcher compileMcpMatcher(ToolRef ref, Map<String, ToolRegistryEntry> toolEntries,
                                                     ToolApprovalRule rule, Set<String> allowedNames) {
        var lookupKey = McpRefKeys.resolveLookupKey(ref, toolEntries);
        if (lookupKey == null || lookupKey.isBlank()) return null;
        var parsed = ToolRef.parseMcpToolId(ref.id, ref.source);
        if (parsed != null && parsed.toolName() != null && !parsed.toolName().isBlank()) {
            return new McpSingleToolMatcher(lookupKey, parsed.toolName(), rule);
        }
        return new McpServerMatcher(lookupKey, allowedNames, rule);
    }

    private static CompiledMatcher compileBuiltinMatcher(ToolRef ref, ToolApprovalRule rule, Set<String> allowedNames) {
        var parsed = ToolRef.parseBuiltinGroupToolId(ref.id);
        if (parsed != null) {
            return new BuiltinMatcher(parsed.groupId(), Set.of(parsed.toolName()), rule);
        }
        return new BuiltinMatcher(ref.id, allowedNames, rule);
    }

    private static ToolApprovalRule mergeRules(ToolApprovalRule first, ToolApprovalRule second) {
        Integer waitTimeout = minNonNull(first.waitTimeoutSeconds(), second.waitTimeoutSeconds());
        Integer tokenTtl = minNonNull(first.tokenTtlSeconds(), second.tokenTtlSeconds());
        String onTimeout = "TERMINATE_TIMEOUT".equals(first.onWaitTimeout()) || "TERMINATE_TIMEOUT".equals(second.onWaitTimeout())
                ? "TERMINATE_TIMEOUT" : first.onWaitTimeout();
        String guideUrl = first.businessGuideUrl() != null ? first.businessGuideUrl() : second.businessGuideUrl();
        return new ToolApprovalRule(first.matchedRefId(), waitTimeout, tokenTtl, onTimeout, guideUrl);
    }

    private static Integer minNonNull(Integer a, Integer b) {
        if (a == null) return b;
        if (b == null) return a;
        return Math.min(a, b);
    }

    private AgentToolApprovalPolicyResolver() {
    }

    private interface CompiledMatcher {
        boolean matches(ToolCall tool, FunctionCall call, String providerId);

        ToolApprovalRule rule();
    }

    private record CompiledPolicy(List<CompiledMatcher> matchers) implements ToolApprovalPolicy {
        @Override
        public Optional<ToolApprovalRule> match(ToolCall tool, FunctionCall call, String providerId) {
            if (tool == null) return Optional.empty();
            ToolApprovalRule winner = null;
            for (var matcher : matchers) {
                if (matcher.matches(tool, call, providerId)) {
                    winner = winner == null ? matcher.rule() : mergeRules(winner, matcher.rule());
                }
            }
            return Optional.ofNullable(winner);
        }

        @Override
        public boolean isEmpty() {
            return matchers.isEmpty();
        }
    }

    private record ApiOperationMatcher(String functionName, ToolApprovalRule rule) implements CompiledMatcher {
        @Override
        public boolean matches(ToolCall tool, FunctionCall call, String providerId) {
            return "api".equals(tool.getSourceType()) && functionName.equals(tool.getName());
        }
    }

    private record ApiServiceMatcher(String namespace, Set<String> allowedNames, ToolApprovalRule rule) implements CompiledMatcher {
        @Override
        public boolean matches(ToolCall tool, FunctionCall call, String providerId) {
            return "api".equals(tool.getSourceType())
                    && namespace.equals(tool.getNamespace())
                    && (allowedNames == null || allowedNames.contains(tool.getName()));
        }
    }

    private record ApiAppMatcher(String namespacePrefix, Set<String> allowedNames, ToolApprovalRule rule) implements CompiledMatcher {
        @Override
        public boolean matches(ToolCall tool, FunctionCall call, String providerId) {
            return "api".equals(tool.getSourceType())
                    && tool.getNamespace() != null
                    && tool.getNamespace().startsWith(namespacePrefix)
                    && (allowedNames == null || allowedNames.contains(tool.getName()));
        }
    }

    private record McpSingleToolMatcher(String serverName, String toolName, ToolApprovalRule rule) implements CompiledMatcher {
        @Override
        public boolean matches(ToolCall tool, FunctionCall call, String providerId) {
            return tool instanceof McpToolCall mcp
                    && serverName.equals(mcp.getServerName())
                    && toolName.equals(mcp.getName());
        }
    }

    private record McpServerMatcher(String serverName, Set<String> allowedNames, ToolApprovalRule rule) implements CompiledMatcher {
        @Override
        public boolean matches(ToolCall tool, FunctionCall call, String providerId) {
            return tool instanceof McpToolCall mcp
                    && serverName.equals(mcp.getServerName())
                    && (allowedNames == null || allowedNames.contains(mcp.getName()));
        }
    }

    private record BuiltinMatcher(String refId, Set<String> allowedNames, ToolApprovalRule rule) implements CompiledMatcher {
        @Override
        public boolean matches(ToolCall tool, FunctionCall call, String providerId) {
            if (!"builtin".equals(tool.getSourceType())) return false;
            if (allowedNames != null) return allowedNames.contains(tool.getName());
            var builtinColon = "builtin:" + tool.getName();
            var builtinDash = "builtin-" + tool.getName();
            return refId != null && (refId.equals(tool.getName()) || refId.equals(providerId)
                    || builtinColon.equals(refId) || builtinDash.equals(refId));
        }
    }

    private record LlmCallMatcher(String refId, ToolApprovalRule rule) implements CompiledMatcher {
        @Override
        public boolean matches(ToolCall tool, FunctionCall call, String providerId) {
            return refId != null && (refId.equals(providerId) || refId.equals(tool.getNamespace())
                    || "llm_call".equals(tool.getSourceType()) && refId.endsWith(":" + tool.getName()));
        }
    }
}
