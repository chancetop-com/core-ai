package ai.core.tool;

import java.util.Locale;
import java.util.function.Consumer;

/**
 * Handles sandbox task polling, cancellation, consecutive-miss tracking (K1),
 * and terminal job-state classification for {@link ToolCallAsyncTaskManager}.
 *
 * @author stephen
 */
final class SandboxAsyncTaskRunner {
    private final ManagedTaskCompletionBridge completionBridge;
    private final Consumer<AsyncTaskData> saver;
    private final Consumer<AsyncTaskData> budgetExhaustedNotifier;

    SandboxAsyncTaskRunner(ManagedTaskCompletionBridge completionBridge,
                           Consumer<AsyncTaskData> saver,
                           Consumer<AsyncTaskData> budgetExhaustedNotifier) {
        this.completionBridge = completionBridge;
        this.saver = saver;
        this.budgetExhaustedNotifier = budgetExhaustedNotifier;
    }

    ToolCallResult poll(ToolCallAsyncTaskManager owner, AsyncTaskData data) {
        var poller = owner.sandboxTaskPoller;
        var result = poller == null ? null : poller.poll(data.sessionId, data.sandboxTaskId);
        if (result == null) {
            data.pollCount++;
            data.consecutiveMisses++;
            data.lastPolledAtMs = System.currentTimeMillis();
            if (data.consecutiveMisses >= owner.sandboxLostPolls) {
                return lose(owner, data, "sandbox task is no longer reachable");
            }
            saver.accept(data);
            return ToolCallResult.pending(data.taskId, "Sandbox task is not reachable right now");
        }
        var text = result.getResult() == null ? "" : result.getResult();
        if (result.isFailed() && text.toLowerCase(Locale.ROOT).startsWith("task not found")) {
            return lose(owner, data, text);
        }
        return finishObservation(owner, data, result);
    }

    ToolCallResult cancel(ToolCallAsyncTaskManager owner, AsyncTaskData data) {
        if (data.status == ToolCallResult.Status.COMPLETED || data.status == ToolCallResult.Status.FAILED) {
            return ToolCallResult.failed("Task already finished: " + data.taskId);
        }
        var canceller = owner.sandboxTaskCanceller;
        if (canceller == null) {
            return ToolCallResult.failed("SANDBOX_TASK_CANCEL_UNSUPPORTED: no sandbox cancel relay is configured");
        }
        var result = canceller.cancel(data.sessionId, data.sandboxTaskId);
        if (result == null) {
            return ToolCallResult.failed("SANDBOX_TASK_UNREACHABLE: sandbox is not reachable right now");
        }
        var text = result.getResult() == null ? "" : result.getResult();
        if (text.contains("SANDBOX_TASK_CANCEL_UNSUPPORTED")) return result;
        if (result.isFailed() && text.toLowerCase(Locale.ROOT).startsWith("task not found")) {
            return lose(owner, data, text);
        }
        if (result.isHardFailure()) return result;
        return finishObservation(owner, data, result);
    }

    private ToolCallResult finishObservation(ToolCallAsyncTaskManager owner, AsyncTaskData data, ToolCallResult result) {
        data.status = result.getStatus();
        data.lastMessage = result.getResult();
        data.lastPolledAtMs = System.currentTimeMillis();
        data.pollCount++;
        data.consecutiveMisses = 0;
        data.applySandboxStats(result.getStats());
        classifyTerminalState(owner, data, result);
        saver.accept(data);
        var named = result.withToolName(data.toolName);
        if (!named.isTerminal()) return named;
        if (ToolCallAsyncTaskManager.JOB_STATE_BUDGET_EXHAUSTED.equals(data.jobState)) {
            named = named.snapshotCopy().withResult(
                    BudgetExhaustedResultFormatter.appendContract(named.getResult(), data, owner.autoResumeEnabled));
            budgetExhaustedNotifier.accept(data);
        }
        completionBridge.complete(data.taskId, named);
        owner.announceSandboxTerminal(data, named);
        return named;
    }

    private void classifyTerminalState(ToolCallAsyncTaskManager owner, AsyncTaskData data, ToolCallResult result) {
        if (result.isCompleted()) {
            if (data.jobState == null) data.jobState = ToolCallAsyncTaskManager.JOB_STATE_COMPLETED;
            return;
        }
        if (!result.isFailed()) return;
        if ("cancelled".equalsIgnoreCase(data.taskStatus)
                || ToolCallAsyncTaskManager.JOB_STATE_CANCELLED.equalsIgnoreCase(data.jobState)) {
            data.jobState = ToolCallAsyncTaskManager.JOB_STATE_CANCELLED;
            if (data.errorCode == null) data.errorCode = "JOB_CANCELLED";
            return;
        }
        if (ToolCallAsyncTaskManager.JOB_STATE_BUDGET_EXHAUSTED.equalsIgnoreCase(data.jobState)
                || "JOB_BUDGET_EXHAUSTED".equals(data.errorCode)) {
            markBudgetExhausted(owner, data);
            return;
        }
        if (data.jobState == null) {
            data.jobState = ToolCallAsyncTaskManager.JOB_STATE_FAILED;
            if (data.errorCode == null) data.errorCode = "JOB_EXECUTION_FAILED";
        }
    }

    private void markBudgetExhausted(ToolCallAsyncTaskManager owner, AsyncTaskData data) {
        data.jobState = ToolCallAsyncTaskManager.JOB_STATE_BUDGET_EXHAUSTED;
        data.errorCode = "JOB_BUDGET_EXHAUSTED";
        if (!owner.autoResumeEnabled && data.resumeConfirmationState == null) {
            data.resumeConfirmationState = ToolCallAsyncTaskManager.RESUME_STATE_PENDING;
            data.confirmationExpiresAtMs = System.currentTimeMillis() + owner.resumeConfirmationTtlMs;
        }
    }

    private ToolCallResult lose(ToolCallAsyncTaskManager owner, AsyncTaskData data, String detail) {
        data.status = ToolCallResult.Status.FAILED;
        data.jobState = ToolCallAsyncTaskManager.JOB_STATE_LOST;
        data.errorCode = "SANDBOX_TASK_LOST";
        data.lastMessage = "SANDBOX_TASK_LOST: " + detail;
        data.lastPolledAtMs = System.currentTimeMillis();
        data.pollCount++;
        saver.accept(data);
        var result = ToolCallResult.failed(data.lastMessage)
                .withToolName(data.toolName)
                .withStats("jobState", ToolCallAsyncTaskManager.JOB_STATE_LOST)
                .withStats("errorCode", "SANDBOX_TASK_LOST");
        if (data.checkpointPath != null) result.withStats("checkpointPath", data.checkpointPath);
        if (data.checkpointExists != null) result.withStats("checkpointExists", data.checkpointExists);
        if (data.logPath != null) result.withStats("logPath", data.logPath);
        completionBridge.complete(data.taskId, result);
        owner.announceSandboxTerminal(data, result);
        return result;
    }
}
