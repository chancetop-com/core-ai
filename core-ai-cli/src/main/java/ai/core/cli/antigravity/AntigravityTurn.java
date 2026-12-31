package ai.core.cli.antigravity;

import ai.core.agent.ExecutionContext;
import ai.core.llm.streaming.StreamingCallback;
import ai.core.llm.domain.FunctionCall;
import ai.core.llm.domain.Usage;
import ai.core.session.ServerPermissionLifecycle;
import ai.core.tool.ToolCallResult;
import com.fasterxml.jackson.databind.JsonNode;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Passes on what agy does during one turn as the events of a core-ai turn.
 *
 * @author xander
 */
final class AntigravityTurn {
    private static final String WARNING_KEY = "agy.security.warning";

    private static JsonNode option(JsonNode params, String kind) {
        for (var option : params.path("options")) {
            if (kind.equals(option.path("kind").asText())) return option;
        }
        return null;
    }

    private static JsonNode outcome(JsonNode option) {
        var result = AcpConnection.object();
        var outcome = result.putObject("outcome");
        outcome.put("outcome", option == null ? "cancelled" : "selected");
        if (option != null) outcome.put("optionId", option.path("optionId").asText());
        return result;
    }

    /** agy attaches a warning to the options of a call it finds risky. */
    private static boolean warned(JsonNode params) {
        for (var option : params.path("options")) {
            if (option.path("_meta").has(WARNING_KEY)) return true;
        }
        return false;
    }

    private static Usage usage(JsonNode counts) {
        int cached = counts.path("cachedReadTokens").asInt();
        int written = counts.path("cachedWriteTokens").asInt();
        int input = counts.path("inputTokens").asInt() + cached + written;
        int output = counts.path("outputTokens").asInt();
        var usage = new Usage(input, output, input + output);
        var details = new Usage.PromptTokensDetails();
        details.cachedTokens = cached;
        usage.setPromptTokensDetails(details);
        return usage;
    }

    private final ExecutionContext context;
    private final StreamingCallback callback;
    private final ServerPermissionLifecycle permissions;
    /** Clients show one approval at a time, and agy may ask for several calls at once. */
    private final ReentrantLock approvals = new ReentrantLock(true);
    /** Also guards everything below: updates and permission requests arrive on different threads. */
    private final Map<String, OpenCall> openCalls = new LinkedHashMap<>();
    private final Set<String> knownCalls = new HashSet<>();
    private final StringBuilder reasoning = new StringBuilder();
    private final StringBuilder reply = new StringBuilder();
    private String replyId;
    private String quotaNotice;
    private JsonNode counts;
    private boolean over;

    AntigravityTurn(ExecutionContext context, ServerPermissionLifecycle permissions) {
        this.context = context;
        this.callback = context.getStreamingCallback();
        this.permissions = permissions;
    }

    void update(JsonNode update) {
        synchronized (openCalls) {
            if (!over) accept(update);
        }
    }

    private void accept(JsonNode update) {
        switch (update.path("sessionUpdate").asText()) {
            case "agent_message_chunk" -> text(update.path("content").path("text").asText(""), update.path("messageId").asText(""));
            case "agent_thought_chunk" -> thought(update.path("content").path("text").asText(""));
            case "tool_call", "tool_call_update" -> toolCall(update);
            case "usage_update" -> {
                var turnUsage = update.path("_meta").path("antigravity").path("turnUsage");
                if (turnUsage.isObject()) counts = turnUsage;
            }
            default -> {
                // titles, command lists and whatever later versions add
            }
        }
    }

    private void text(String chunk, String messageId) {
        if (chunk.isEmpty()) return;
        endReasoning();
        if (AgyFailures.isQuotaNotice(chunk)) {
            quotaNotice = chunk;
            return;
        }
        // whatever stopped it, it went on
        quotaNotice = null;
        if (!messageId.equals(replyId)) {
            // a paragraph of its own, unless a tool call already separates them
            if (!reply.isEmpty()) callback.onChunk("\n\n");
            reply.setLength(0);
            replyId = messageId;
        }
        reply.append(chunk);
        callback.onChunk(chunk);
    }

    private void thought(String chunk) {
        if (chunk.isEmpty()) return;
        reasoning.append(chunk);
        callback.onReasoningChunk(chunk);
    }

    private void endReasoning() {
        if (reasoning.isEmpty()) return;
        callback.onReasoningComplete(reasoning.toString());
        reasoning.setLength(0);
    }

    private FunctionCall toolCall(JsonNode toolCall) {
        var id = toolCall.path("toolCallId").asText("");
        if (id.isEmpty()) return null;
        if (knownCalls.add(id)) {
            endReasoning();
            reply.setLength(0);
            replyId = null;
            var call = AgyTools.toFunctionCall(toolCall);
            openCalls.put(id, new OpenCall(call, System.currentTimeMillis(), AgyTools.isDaemon(toolCall)));
            permissions.toolStarted(call, context);
        }
        var open = openCalls.get(id);
        if (open == null) return null;
        if (!open.daemon() && AgyTools.isDaemon(toolCall)) {
            open = new OpenCall(open.call(), open.startedAt(), true);
            openCalls.put(id, open);
        }
        var status = toolCall.path("status").asText();
        if ("completed".equals(status)) end(id, ToolCallResult.completed(AgyTools.result(toolCall)));
        else if ("failed".equals(status)) end(id, ToolCallResult.failed(AgyTools.result(toolCall)));
        else if ("cancelled".equals(status)) {
            var detail = AgyTools.result(toolCall);
            end(id, ToolCallResult.failed(detail.isBlank() ? "cancelled" : "cancelled: " + detail));
        }
        return open.call();
    }

    private void end(String id, ToolCallResult result) {
        var open = openCalls.remove(id);
        if (open == null) return;
        permissions.afterTool(open.call(), context, result.withDuration(System.currentTimeMillis() - open.startedAt()));
    }

    /** Waits for the user. Runs beside the updates, which keep coming for other calls. */
    JsonNode permission(JsonNode params) {
        FunctionCall call;
        synchronized (openCalls) {
            call = over ? null : toolCall(params.path("toolCall"));
        }
        var allow = option(params, "allow_once");
        if (call == null || allow == null) return outcome(option(params, "reject_once"));
        approvals.lock();
        try {
            if (isOver() || context.isCancelled()) return outcome(null);
            var allowed = permissions.permitted(call, context, warned(params));
            return outcome(context.isCancelled() ? null : allowed ? allow : option(params, "reject_once"));
        } finally {
            approvals.unlock();
        }
    }

    private boolean isOver() {
        synchronized (openCalls) {
            return over;
        }
    }

    /** Ends the turn for good: later updates belong to no turn. @return the last thing agy said */
    Result finish(JsonNode answer) {
        synchronized (openCalls) {
            endReasoning();
            boolean normalEnd = answer != null && !context.isCancelled();
            for (var id : List.copyOf(openCalls.keySet())) {
                var open = openCalls.get(id);
                var result = normalEnd && open != null && open.daemon()
                        ? ToolCallResult.asyncLaunched(null, "Running in background (daemon).")
                        : ToolCallResult.failed("The turn ended before this call did.");
                end(id, result);
            }
            over = true;
            var total = answer != null && answer.path("usage").isObject() ? answer.path("usage") : counts;
            return new Result(reply.toString(), quotaNotice, total == null ? null : usage(total));
        }
    }

    record Result(String reply, String quotaNotice, Usage usage) {
    }

    private record OpenCall(FunctionCall call, long startedAt, boolean daemon) {
    }
}
