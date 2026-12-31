package ai.core.context;

import ai.core.agent.ExecutionContext;
import ai.core.agent.LiveMessages;
import ai.core.agent.lifecycle.AbstractLifecycle;
import ai.core.llm.ContextWindowErrors;
import ai.core.llm.domain.CompletionRequest;
import ai.core.llm.domain.FunctionCall;
import ai.core.llm.domain.Message;
import ai.core.sandbox.Sandbox;
import ai.core.tool.ToolCall;
import ai.core.tool.ToolCallResult;
import ai.core.utils.MessageTokenCounterUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

/**
 * @author xander
 */
public class CompressionLifecycle extends AbstractLifecycle {
    private static final Logger LOGGER = LoggerFactory.getLogger(CompressionLifecycle.class);
    private static final Set<String> PROGRESS_TOOLS = Set.of("write_file", "edit_file", "hash_edit_file");
    private static final Set<String> ARCHIVE_READ_TOOLS = Set.of("read_file", "hash_read_file", "run_bash_command");

    private static String sessionId(ExecutionContext executionContext) {
        return executionContext != null ? executionContext.getSessionId() : null;
    }

    private static Sandbox sandbox(ExecutionContext executionContext) {
        return executionContext != null ? executionContext.getSandbox() : null;
    }

    private static boolean canReadArchive(ExecutionContext executionContext) {
        var registry = executionContext != null ? executionContext.getToolRegistry() : null;
        if (registry == null) return false;
        return registry.getToolCalls().stream()
            .map(ToolCall::getName)
            .filter(name -> name != null)
            .anyMatch(ARCHIVE_READ_TOOLS::contains);
    }

    private final Compression compression;
    private final CompressionThrashGuard thrashGuard;

    public CompressionLifecycle(Compression compression) {
        this(compression, new CompressionThrashGuard());
    }

    CompressionLifecycle(Compression compression, CompressionThrashGuard thrashGuard) {
        this.compression = compression;
        this.thrashGuard = thrashGuard;
    }

    @Override
    public void beforeAgentRun(AtomicReference<String> query, ExecutionContext executionContext) {
        thrashGuard.beginRun();
    }

    @Override
    @SuppressWarnings("PMD.CompareObjectsWithEquals")
    public void beforeModel(CompletionRequest request, ExecutionContext executionContext) {
        if (request == null || request.messages == null) {
            return;
        }
        thrashGuard.check(compression.getMaxContextTokens());
        var budget = executionContext == null ? null : executionContext.getRunBudget();
        if (budget != null && budget.tokens() != null
                && budget.tokens().remainingTokens() <= budget.tokens().reserveTokens()) {
            LOGGER.debug("Skipping compression: token budget is in its reserve");
            return;
        }

        var messages = LiveMessages.snapshot(request.messages);
        String sid = sessionId(executionContext);
        Sandbox sb = sandbox(executionContext);
        boolean archiveEnabled = canReadArchive(executionContext);

        List<Message> working = ToolResultMicroCompactor.compact(
                messages, compression.getMaxContextTokens(), compression.getTriggerThreshold(), sid, sb, archiveEnabled);
        if (working != messages) {
            LiveMessages.replaceFirst(request.messages, messages.size(), working);
            LOGGER.debug("Micro-compacted stale tool results before model call");
        }

        List<Message> compressed = compression.compress(working, sid, sb, archiveEnabled);
        if (compressed == working) return;
        LiveMessages.replaceFirst(request.messages, working.size(), compressed);
        thrashGuard.onCompression();
        LOGGER.debug("Messages compressed before model call, agent messages updated in-place");
    }

    @Override
    @SuppressWarnings("PMD.CompareObjectsWithEquals")
    public boolean onModelError(CompletionRequest request, RuntimeException error, ExecutionContext executionContext) {
        if (request == null || request.messages == null || !ContextWindowErrors.isContextWindowExceeded(error)) {
            return false;
        }

        var messages = LiveMessages.snapshot(request.messages);
        int observedTokens = MessageTokenCounterUtil.count(messages);
        if (observedTokens <= 0) {
            return false;
        }
        int declaredLimit = ContextWindowErrors.declaredLimit(error.getMessage());
        int learnedWindow = declaredLimit > 0 ? declaredLimit : (int) (observedTokens * 0.8);
        compression.learnContextWindow(request.model, learnedWindow);

        int before = messages.size();
        String sid = sessionId(executionContext);
        Sandbox sb = sandbox(executionContext);
        boolean archiveEnabled = canReadArchive(executionContext);

        List<Message> compressed = compression.forceCompress(messages, sid, sb, archiveEnabled);
        int afterForceTokens = compressed == messages ? observedTokens : MessageTokenCounterUtil.count(compressed);

        List<Message> working = afterForceTokens < observedTokens ? compressed : messages;
        int workingTokens = Math.min(afterForceTokens, observedTokens);

        List<Message> result = workingTokens < learnedWindow && workingTokens < observedTokens
                ? working
                : shrinkIfNeeded(working, Math.min(learnedWindow, workingTokens), sid, sb, archiveEnabled);
        int finalTokens = result == working ? workingTokens : MessageTokenCounterUtil.count(result);

        if (finalTokens >= observedTokens) {
            LOGGER.warn("context window exceeded but compression could not shrink the conversation, model={}, tokens={}",
                    request.model, observedTokens);
            return false;
        }
        LiveMessages.replaceFirst(request.messages, before, result);
        thrashGuard.onCompression();
        LOGGER.warn("recovered from a context-window rejection, model={}, tokens={}->{}, learnedWindow={}, messages={}->{}",
                request.model, observedTokens, finalTokens, learnedWindow, before, result.size());
        return true;
    }

    @SuppressWarnings("PMD.CompareObjectsWithEquals")
    private List<Message> shrinkIfNeeded(List<Message> working, int limit, String sid, Sandbox sb, boolean archiveEnabled) {
        List<Message> shrunk = EmergencyContextShrinker.shrink(working, limit, sid, sb, archiveEnabled);
        if (shrunk == working) {
            return working;
        }
        return MessageTokenCounterUtil.count(shrunk) < MessageTokenCounterUtil.count(working) ? shrunk : working;
    }

    @Override
    public void afterTool(FunctionCall functionCall, ExecutionContext executionContext, ToolCallResult toolResult) {
        thrashGuard.onToolCall(functionCall);
        if (functionCall.function != null && toolResult != null && toolResult.isCompleted()
                && PROGRESS_TOOLS.contains(functionCall.function.name)) {
            thrashGuard.onProgress();
        }

        if (toolResult == null || !toolResult.isCompleted()) {
            return;
        }

        String result = toolResult.getResult();
        if (result == null || result.isEmpty()) {
            return;
        }

        String sessionId = executionContext != null ? executionContext.getSessionId() : null;
        var sandbox = executionContext != null ? executionContext.getSandbox() : null;
        String toolName = functionCall.function != null ? functionCall.function.name : "unknown";

        try {
            String compressed = compression.compressToolResult(toolName, result, sessionId, sandbox);
            if (!compressed.equals(result)) {
                toolResult.withResult(compressed);
                LOGGER.debug("Tool result compressed for {}", toolName);
            }
        } catch (RuntimeException e) {
            // compression is best-effort, never fail the turn because of it, keep the original result
            LOGGER.warn("Failed to compress tool result for {}, keeping original", toolName, e);
        }
    }
}
