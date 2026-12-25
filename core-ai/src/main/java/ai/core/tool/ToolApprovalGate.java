package ai.core.tool;

import ai.core.agent.ExecutionContext;
import ai.core.agent.NodeStatus;
import ai.core.llm.domain.FunctionCall;
import ai.core.tool.approval.AgentPauseState;
import ai.core.tool.approval.ApprovedCallReceipt;
import ai.core.tool.approval.CanonicalToolArguments;
import ai.core.tool.approval.PendingToolApproval;
import ai.core.tool.mcp.McpToolCall;

import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;

/**
 * @author Stephen
 */
final class ToolApprovalGate {
    static ToolCallResult check(ToolCall tool, FunctionCall functionCall, Map<String, Object> args,
                                ExecutionContext context, Consumer<NodeStatus> statusUpdater) {
        if (context == null) return null;
        var policy = context.getToolApprovalPolicy();
        if (policy == null || policy.isEmpty()) return null;
        var matched = policy.match(tool, functionCall, tool.getNamespace());
        if (matched.isEmpty()) return null;
        var evalMode = context.getCustomVariable("__eval_mode");
        if (Boolean.TRUE.equals(evalMode) || evalMode instanceof String s && "true".equalsIgnoreCase(s)) {
            return ToolCallResult.failed("[EVAL_MODE_APPROVAL_BLOCKED] Tool '" + tool.getName()
                    + "' requires user approval and is blocked in evaluation mode.")
                    .withToolName(tool.getName());
        }
        var rule = matched.get();
        var canonical = CanonicalToolArguments.canonicalize(args);
        functionCall.function.arguments = canonical.canonicalJson();
        var displaySource = tool instanceof McpToolCall mcp ? mcp.getServerLabel() : tool.getNamespace();
        var pending = new PendingToolApproval(
                functionCall.id,
                tool.getName(),
                tool.getSourceType(),
                tool.getNamespace(),
                displaySource,
                rule.matchedRefId(),
                canonical.canonicalJson(),
                canonical.sha256Hex(),
                rule.waitTimeoutSeconds(),
                rule.tokenTtlSeconds(),
                rule.onWaitTimeout(),
                rule.businessGuideUrl()
        );
        context.setPauseState(new AgentPauseState(pending, functionCall));
        statusUpdater.accept(NodeStatus.WAITING_FOR_USER_APPROVAL);
        return ToolCallResult.waitUserApproval(functionCall.id, tool.getName(), canonical.canonicalJson(),
                "Tool call requires user approval");
    }

    static FrozenValidation validateFrozen(ToolCall tool, FunctionCall frozenCall, ApprovedCallReceipt receipt) {
        if (receipt == null || frozenCall == null || frozenCall.function == null
                || !Objects.equals(receipt.callId(), frozenCall.id)
                || !Objects.equals(receipt.toolName(), tool.getName())) {
            return FrozenValidation.error(ToolCallResult.hardFailed("APPROVAL_RECEIPT_MISMATCH: approved receipt does not match tool call")
                    .withToolName(tool.getName()));
        }
        Map<String, Object> args;
        try {
            args = CanonicalToolArguments.parseCanonicalMap(frozenCall.function.arguments);
        } catch (RuntimeException e) {
            return FrozenValidation.error(ToolCallResult.hardFailed("APPROVAL_ARGS_PARSE_FAILED: " + e.getMessage(), e)
                    .withToolName(tool.getName()));
        }
        var canonical = CanonicalToolArguments.canonicalize(args);
        if (!canonical.sha256Hex().equals(receipt.argsSha256())) {
            return FrozenValidation.error(ToolCallResult.hardFailed("APPROVAL_ARGS_DIGEST_MISMATCH: frozen arguments digest does not match approved receipt")
                    .withToolName(tool.getName()));
        }
        frozenCall.function.arguments = canonical.canonicalJson();
        return FrozenValidation.ok(args);
    }

    private ToolApprovalGate() {
    }

    record FrozenValidation(Map<String, Object> args, ToolCallResult errorResult) {
        static FrozenValidation ok(Map<String, Object> args) {
            return new FrozenValidation(args, null);
        }

        static FrozenValidation error(ToolCallResult error) {
            return new FrozenValidation(null, error);
        }
    }
}
