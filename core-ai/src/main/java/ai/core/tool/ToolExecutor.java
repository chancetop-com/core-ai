package ai.core.tool;

import ai.core.agent.AgentHarnessOptions;
import ai.core.agent.ExecutionContext;
import ai.core.agent.NodeStatus;
import ai.core.agent.guard.RunHarnessState;
import ai.core.agent.guard.ToolEvidenceRecord;
import ai.core.agent.lifecycle.AbstractLifecycle;
import ai.core.llm.domain.FunctionCall;
import ai.core.llm.domain.Usage;
import ai.core.sandbox.Sandbox;
import ai.core.sandbox.SandboxImageReader;
import ai.core.telemetry.AgentTracer;
import ai.core.tool.approval.ApprovedCallReceipt;
import ai.core.tool.approval.CanonicalToolArguments;
import ai.core.tool.async.AsyncToolTaskExecutor;
import ai.core.tool.mcp.McpToolCall;
import ai.core.tool.tools.AsyncTaskOutputTool;
import ai.core.tool.tools.DecideTool;
import ai.core.tool.tools.ReadFileTool;
import ai.core.tool.tools.WriteFileTool;
import ai.core.tool.tools.WriteTodosTool;
import ai.core.tool.wait.RuntimeWaitTool;
import ai.core.tool.wait.TaskAwaitCoordinator;
import ai.core.utils.JsonUtil;
import core.framework.crypto.Hash;
import core.framework.json.JSON;
import core.framework.util.Strings;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanContext;
import io.opentelemetry.context.Context;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * @author stephen
 */
public class ToolExecutor {
    private static final Logger LOGGER = LoggerFactory.getLogger(ToolExecutor.class);

    public static void setSleepPollListener(SleepPollListener listener) {
        SandboxJobToolGuard.setSleepPollListener(listener);
    }

    private final List<AbstractLifecycle> lifecycles;
    private final AgentTracer tracer;
    private final Consumer<NodeStatus> statusUpdater;
    private final BiConsumer<String, Usage> llmUsageConsumer;
    private final Supplier<SpanContext> llmSpanContextSupplier;
    private boolean authenticated = false;

    public ToolExecutor(List<AbstractLifecycle> lifecycles, AgentTracer tracer, Consumer<NodeStatus> statusUpdater,
                        Supplier<SpanContext> llmSpanContextSupplier) {
        this(lifecycles, tracer, statusUpdater, null, llmSpanContextSupplier);
    }

    public ToolExecutor(List<AbstractLifecycle> lifecycles, AgentTracer tracer, Consumer<NodeStatus> statusUpdater,
                        BiConsumer<String, Usage> llmUsageConsumer, Supplier<SpanContext> llmSpanContextSupplier) {
        this.lifecycles = lifecycles;
        this.tracer = tracer;
        this.statusUpdater = statusUpdater;
        this.llmUsageConsumer = llmUsageConsumer;
        this.llmSpanContextSupplier = llmSpanContextSupplier;
    }

    public void setAuthenticated(boolean authenticated) {
        this.authenticated = authenticated;
    }

    public ToolCallResult execute(ToolCall tool, FunctionCall functionCall, ExecutionContext context) {
        Map<String, Object> args;
        try {
            args = prepareArguments(tool, functionCall, context);
        } catch (RuntimeException e) {
            return malformedArgumentsResult(tool, e);
        }

        var argsBefore = functionCall.function.arguments;
        var refusal = ToolCallChecks.refusal(functionCall, lifecycles, context);
        if (refusal != null) return refusal;
        if (!Objects.equals(argsBefore, functionCall.function.arguments)) {
            try {
                args = prepareArguments(tool, functionCall, context);
            } catch (RuntimeException e) {
                return malformedArgumentsResult(tool, e);
            }
        }
        var result = executeWithoutLifecycle(tool, functionCall, args, context);
        if (!result.isWaitingUserApproval()) {
            lifecycles.forEach(lc -> lc.afterTool(functionCall, context, result));
        }
        return result;
    }

    private Map<String, Object> prepareArguments(ToolCall tool, FunctionCall functionCall, ExecutionContext context) {
        var args = tool.parseArguments(functionCall.function.arguments);
        tool.applyContextArguments(args, context);
        tool.normalizeArguments(args);
        functionCall.function.arguments = JsonUtil.toJson(args);
        return args;
    }

    public ToolCallResult executeApprovedFrozen(ToolCall tool, FunctionCall frozenCall,
                                                ApprovedCallReceipt receipt, ExecutionContext context) {
        var validated = ToolApprovalGate.validateFrozen(tool, frozenCall, receipt);
        if (validated.errorResult() != null) return validated.errorResult();
        lifecycles.forEach(lc -> lc.beforeTool(frozenCall, context));
        var result = doExecute(tool, frozenCall, validated.args(), context, false, true);
        lifecycles.forEach(lc -> lc.afterTool(frozenCall, context, result));
        return result;
    }

    public ToolCallResult executeWithoutLifecycle(ToolCall tool, FunctionCall functionCall, ExecutionContext context) {
        return executeWithoutLifecycle(tool, functionCall, context, false);
    }

    public ToolCallResult executeWithoutLifecycle(ToolCall tool, FunctionCall functionCall, Map<String, Object> args, ExecutionContext context) {
        applyContextArguments(tool, functionCall, args, context);
        return doExecute(tool, functionCall, args, context, false);
    }

    private ToolCallResult executeWithoutLifecycle(ToolCall tool, FunctionCall functionCall, ExecutionContext context, boolean isolatedTrace) {
        try {
            var args = tool.parseArguments(functionCall.function.arguments);
            applyContextArguments(tool, functionCall, args, context);
            return doExecute(tool, functionCall, args, context, isolatedTrace);
        } catch (RuntimeException e) {
            return malformedArgumentsResult(tool, e);
        }
    }

    public ToolCallResult executeWithoutLifecycleIsolated(ToolCall tool, FunctionCall functionCall, ExecutionContext context) {
        return executeWithoutLifecycle(tool, functionCall, context, true);
    }

    private void applyContextArguments(ToolCall tool, FunctionCall functionCall, Map<String, Object> args, ExecutionContext context) {
        if (tool.applyContextArguments(args, context)) {
            functionCall.function.arguments = JsonUtil.toJson(args);
        }
    }

    private ToolCallResult malformedArgumentsResult(ToolCall tool, RuntimeException error) {
        if (WriteTodosTool.WT_TOOL_NAME.equals(tool.getName())) {
            LOGGER.warn("ignoring malformed write_todos arguments: {}", error.getMessage());
            return ToolCallResult.completed("The todo update was ignored because its arguments were not valid JSON. Continue with the current task.");
        }
        return ToolCallResult.failed(malformedArgumentsMessage(tool), error);
    }

    private String malformedArgumentsMessage(ToolCall tool) {
        if (WriteFileTool.TOOL_NAME.equals(tool.getName())) {
            return "write_file arguments are not valid JSON. The content is likely too large or contains heavily escaped code. "
                    + "Write the file skeleton first, then use edit_file to append one chapter or logical section at a time.";
        }
        return "Tool arguments are not valid JSON. Fix the arguments and retry this tool call.";
    }

    private ToolCallResult doExecute(ToolCall tool, FunctionCall functionCall, Map<String, Object> args, ExecutionContext context, boolean isolatedTrace) {
        return doExecute(tool, functionCall, args, context, isolatedTrace, false);
    }

    private ToolCallResult doExecute(ToolCall tool, FunctionCall functionCall, Map<String, Object> args,
                                     ExecutionContext context, boolean isolatedTrace, boolean skipApprovalGate) {
        var caller = context.getCaller();
        if (caller != null) {
            try (var _ = OutboundCallerContext.set(caller)) {
                return doExecuteWithCaller(tool, functionCall, args, context, isolatedTrace, skipApprovalGate);
            }
        }
        return doExecuteWithCaller(tool, functionCall, args, context, isolatedTrace, skipApprovalGate);
    }

    private ToolCallResult doExecuteWithCaller(ToolCall tool, FunctionCall functionCall, Map<String, Object> args,
                                               ExecutionContext context, boolean isolatedTrace, boolean skipApprovalGate) {
        var sandbox = context.getSandbox();
        var useSandbox = sandbox != null && sandbox.shouldIntercept(tool.getName());

        String saveToFile = ToolResultFileSaver.takeSaveToFile(tool, functionCall, args, sandbox);

        var validationResult = validate(tool, args, useSandbox);
        if (validationResult != null) {
            recordEvidence(context, tool, functionCall, validationResult);
            return validationResult;
        }

        if (!skipApprovalGate) {
            var approvalPause = ToolApprovalGate.check(tool, functionCall, args, context, statusUpdater);
            if (approvalPause != null) return approvalPause;
        }

        var sanitizedArgs = tool.sanitizeTraceArguments(functionCall.function.arguments);
        LOGGER.debug("tool {}: {}", functionCall.function.name, sanitizedArgs);
        var startTime = System.currentTimeMillis();

        ToolCallResult result;
        var waitRequest = tool instanceof RuntimeWaitTool waitTool ? waitTool.prepareWait(args) : null;
        if (waitRequest != null) {
            result = maybeTraceToolSpan(tool, functionCall, isolatedTrace,
                    () -> TaskAwaitCoordinator.getInstance().await(waitRequest, functionCall, context));
        } else if (useSandbox) {
            LOGGER.debug("sandbox intercepting tool: {}", tool.getName());
            result = maybeTraceToolSpan(tool, functionCall, isolatedTrace,
                    () -> executeInSandbox(tool, functionCall, args, context, sandbox));
            result.withStats("executionMode", "sandbox");
            result.withStats("sandboxId", sandbox.getId());
        } else {
            result = executeWithTimeout(tool, functionCall, context, isolatedTrace);
        }

        result.withToolName(tool.getName()).withDuration(System.currentTimeMillis() - startTime);
        consumeLlmUsage(result, context);
        handleAsyncResult(result, tool, functionCall, context);
        result = SandboxJobToolGuard.postExecute(result, tool, args, context);
        if (!isolatedTrace) recordEvidence(context, tool, functionCall, result);
        if (result.isCompleted()) markTaskOutputRead(tool, args, context);

        if (saveToFile != null && result.isCompleted()) {
            result = ToolResultFileSaver.saveResultToFile(saveToFile, result, sandbox, tool.getName());
        } else if (result.isCompleted()) {
            result = ToolResultBudgetPolicy.autoSaveIfNeeded(result, tool, context,
                    (path, savedResult, name) -> ToolResultFileSaver.saveResultToFile(path, savedResult, sandbox, name));
        }

        LOGGER.debug("tool {} completed in {}ms, stats: {}", result.getToolName(), result.getDurationMs(), result.getStats());
        return result;
    }

    private void recordEvidence(ExecutionContext context, ToolCall tool, FunctionCall call, ToolCallResult result) {
        var state = RunHarnessState.of(context);
        if (state == null) return;
        if (tool instanceof McpToolCall) state.stageTimings().addMcpMs(result.getDurationMs());
        if (tool instanceof DecideTool) {
            state.stageTimings().addDecisionMs(result.getDurationMs());
            if (result.isHardFailure() && RunHarnessState.isDecideFailClosed(context)) {
                context.getCustomVariables().put(AgentHarnessOptions.DECISION_FAILURE, Boolean.TRUE);
            }
        }
        var index = context.getCustomVariable(AgentHarnessOptions.TURN_INDEX, Integer.class);
        if (index != null && index == 0) return;
        var summary = argumentSummary(call.function.arguments);
        state.evidenceCollector().recordToolResult(new ToolEvidenceRecord(index == null ? 1 : index, call.id,
            tool.getName(), summary, result.getResult(), !result.isCompleted()));
    }

    private String argumentSummary(String arguments) {
        if (arguments == null) return Hash.sha256Hex("");
        try {
            return CanonicalToolArguments.canonicalizeJson(arguments).sha256Hex();
        } catch (RuntimeException e) {
            return Hash.sha256Hex(arguments);
        }
    }

    private ToolCallResult validate(ToolCall tool, Map<String, Object> args, boolean useSandbox) {
        if (!useSandbox && !authenticated && Boolean.TRUE.equals(tool.isNeedAuth())) {
            statusUpdater.accept(NodeStatus.WAITING_FOR_USER_INPUT);
            return ToolCallResult.failed("This tool call requires user authentication, please ask user to confirm it.");
        }

        var missingParams = tool.findMissingRequiredParams(args);
        if (!missingParams.isEmpty()) {
            LOGGER.warn("tool [{}] call rejected: missing required parameters: {}", tool.getName(), missingParams);
            return ToolCallResult.failed(Strings.format("Tool [{}] call failed: missing required parameters: [{}]. Please provide all required parameters and retry.",
                    tool.getName(), String.join(", ", missingParams)));
        }

        return null;
    }

    private ToolCallResult executeToolCall(ToolCall tool, FunctionCall functionCall, ExecutionContext context, boolean isolatedTrace) {
        context.setCurrentToolCallId(functionCall.id);
        try {
            return maybeTraceToolSpan(tool, functionCall, isolatedTrace,
                    () -> tool.execute(functionCall.function.arguments, context));
        } finally {
            context.clearCurrentToolCallId();
        }
    }

    private ToolCallResult executeInSandbox(ToolCall tool, FunctionCall functionCall, Map<String, Object> args, ExecutionContext context, Sandbox sandbox) {
        var precheck = SandboxJobToolGuard.preExecuteSandbox(tool, functionCall, args, context);
        if (precheck != null) return precheck;
        var token = context.getCancellationToken();
        if (token == null) {
            return callSandbox(tool, functionCall, args, context, sandbox);
        }
        var otelContext = Context.current();
        var threadRef = new AtomicReference<Thread>();
        var future = CompletableFuture.supplyAsync(() -> {
            threadRef.set(Thread.currentThread());
            try (var _ = otelContext.makeCurrent()) {
                return callSandbox(tool, functionCall, args, context, sandbox);
            }
        }, AsyncToolTaskExecutor.getInstance().getExecutor());
        var unbind = token.onCancel(() -> future.cancel(true));
        try {
            token.throwIfCancelled();
            return ToolCallWait.await(future, 0, tool.getName(), context, threadRef).result();
        } catch (ai.core.agent.CancellationException | CancellationException e) {
            LOGGER.warn("sandbox tool call abandoned after cancel, tool={}, reason={}", tool.getName(), token.getReason());
            future.cancel(true);
            return ToolCallResult.failed(Strings.format("tool call cancelled while running in sandbox (reason={}): {}", token.getReason(), tool.getName()));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            future.cancel(true);
            return ToolCallResult.failed(Strings.format("tool call interrupted: {}", tool.getName()));
        } catch (ExecutionException e) {
            var cause = e.getCause();
            return ToolCallResult.hardFailed(Strings.format("tool call failed<sandbox>: {}", cause != null ? cause.getMessage() : e.getMessage()), cause instanceof RuntimeException ex ? ex : new RuntimeException(e));
        } finally {
            unbind.run();
        }
    }

    private ToolCallResult callSandbox(ToolCall tool, FunctionCall functionCall, Map<String, Object> args, ExecutionContext context, Sandbox sandbox) {
        try {
            var imageResult = SandboxImageReader.tryRead(tool.getName(), args, sandbox);
            if (imageResult != null) return imageResult;
            return sandbox.execute(tool.getName(), functionCall.function.arguments, context);
        } catch (RuntimeException e) {
            LOGGER.warn("sandbox execution failed, tool={}", tool.getName(), e);
            return ToolCallResult.hardFailed("SANDBOX_UNAVAILABLE: the sandbox could not run this tool (" + e.getMessage()
                    + "). Tell the user; do not retry sandbox tools until it is fixed.", e);
        } finally {
            recordSandboxSpanAttributes(sandbox);
        }
    }

    private void recordSandboxSpanAttributes(Sandbox sandbox) {
        var span = Span.current();
        if (!span.getSpanContext().isValid()) return;
        span.setAttribute("tool.execution_mode", "sandbox");
        var sandboxId = sandbox.getId();
        if (sandboxId != null && !sandboxId.isBlank()) {
            span.setAttribute("sandbox.id", sandboxId);
        }
    }

    private ToolCallResult executeWithTimeout(ToolCall tool, FunctionCall functionCall, ExecutionContext context, boolean isolatedTrace) {
        long timeoutMs = tool.getRequestedTimeoutMs(functionCall.function.arguments);
        long requestedTimeout = timeoutMs;
        var budget = context.getRunBudget();
        if (budget != null) {
            var decision = budget.admitToolCall(tool.budgetProfile(functionCall.function.arguments, context), timeoutMs);
            if (!decision.allowed()) {
                return ToolCallResult.failed(decision.reason());
            }
            timeoutMs = decision.effectiveTimeoutMs();
        }

        var otelContext = Context.current();
        var threadRef = new AtomicReference<Thread>();
        var future = CompletableFuture.supplyAsync(() -> {
            threadRef.set(Thread.currentThread());
            try (var _ = otelContext.makeCurrent()) {
                return executeToolCall(tool, functionCall, context, isolatedTrace);
            }
        }, AsyncToolTaskExecutor.getInstance().getExecutor());

        try {
            var outcome = ToolCallWait.await(future, timeoutMs, functionCall.function.name, context, threadRef);
            if (timeoutMs < requestedTimeout && !outcome.timedOut() && !outcome.cancelled()) {
                outcome.result().withStats("budget.timeout.requested_ms", requestedTimeout)
                        .withStats("budget.timeout.effective_ms", timeoutMs);
            }
            return outcome.result();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            future.cancel(true);
            var asyncThread = threadRef.get();
            if (asyncThread != null) asyncThread.interrupt();
            return ToolCallWait.interrupted(context, Strings.format("tool call interrupted: {}", functionCall.function.name));
        } catch (ExecutionException e) {
            var cause = e.getCause();
            return ToolCallResult.hardFailed(Strings.format("tool call failed<execute>:\n{}, cause:\n{}", JSON.toJSON(functionCall), cause != null ? cause.getMessage() : e.getMessage()), cause instanceof RuntimeException ex ? ex : new RuntimeException(cause != null ? cause : e));
        }
    }

    private ToolCallResult maybeTraceToolSpan(ToolCall tool, FunctionCall functionCall, boolean isolatedTrace, Supplier<ToolCallResult> action) {
        if (isolatedTrace) return action.get();
        return traceToolSpan(tool, functionCall, action);
    }

    private ToolCallResult traceToolSpan(ToolCall tool, FunctionCall functionCall, Supplier<ToolCallResult> action) {
        if (tracer == null) return action.get();
        var llmSpanContext = llmSpanContextSupplier != null ? llmSpanContextSupplier.get() : null;
        var sanitizedArgs = tool.sanitizeTraceArguments(functionCall.function.arguments);
        return tracer.traceToolCall(functionCall.function.name, sanitizedArgs, llmSpanContext, tool.isSubAgent(), action);
    }

    private void consumeLlmUsage(ToolCallResult result, ExecutionContext context) {
        var budget = context.getRunBudget();
        if (result.getLlmUsage() != null) {
            if (llmUsageConsumer != null) llmUsageConsumer.accept(result.getLlmModel(), result.getLlmUsage());
            if (budget != null) budget.recordExternalUsage("tool", result.getLlmModel(), result.getLlmUsage());
        } else if (budget != null && result.getCostUsd() != null) {
            budget.settleToolCost(result.getCostUsd(), "tool");
        }
    }

    private boolean isFreshTask(ToolCallAsyncTaskManager asyncTaskManager, String taskId, ToolCall tool) {
        var existing = asyncTaskManager.loadTask(taskId);
        if (existing.isEmpty()) return true;
        return existing.get().isTerminal() && tool.getName().equals(existing.get().tool().getName());
    }

    private void markTaskOutputRead(ToolCall tool, Map<String, Object> args, ExecutionContext context) {
        if (!ReadFileTool.TOOL_NAME.equals(tool.getName())) return;
        var taskManager = context.getTaskManager();
        if (taskManager == null) return;
        var path = ToolCall.getStringValue(args, "file_path");
        if (path != null) taskManager.markOutputRead(path);
    }

    private void handleAsyncResult(ToolCallResult result, ToolCall tool, FunctionCall functionCall, ExecutionContext context) {
        if (!result.isPending() && !result.isWaitingForInput()) return;
        if (AsyncTaskOutputTool.TOOL_NAME.equals(tool.getName())) return;

        if (result.isPending()) {
            AsyncToolTaskExecutor.getInstance().bindOwner(result.getTaskId(), context.getSessionId());
        }
        var asyncTaskManager = context.getAsyncTaskManager();
        if (asyncTaskManager != null && !result.isManagedTask() && isFreshTask(asyncTaskManager, result.getTaskId(), tool)) {
            asyncTaskManager.storeTask(new ToolCallAsyncTask(result.getTaskId(), tool, functionCall, result), context.getSessionId());
        }
        statusUpdater.accept(result.isPending() ? NodeStatus.WAITING_FOR_ASYNC_TASK : NodeStatus.WAITING_FOR_USER_INPUT);
    }

    @FunctionalInterface
    public interface SleepPollListener {
        void onSleepPollDetected(String sessionId, List<String> activeJobIds, int sleepSeconds, boolean timedOut);
    }
}
