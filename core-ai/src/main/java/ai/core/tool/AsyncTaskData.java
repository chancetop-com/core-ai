package ai.core.tool;

import ai.core.llm.domain.FunctionCall;

import java.time.Instant;
import java.util.Map;

/**
 * Persisted shape of one async task. Rebuilt from the task facts on every poll; the delivery fields
 * (who owns it, what it still owes) are carried over instead of recomputed.
 *
 * @author stephen
 */
public class AsyncTaskData {
    private static String stringStat(Map<String, Object> stats, String key) {
        if (stats == null) return null;
        var v = stats.get(key);
        if (v == null) return null;
        var s = String.valueOf(v);
        return s.isBlank() ? null : s;
    }

    private static Long longStat(Map<String, Object> stats, String key) {
        if (stats == null) return null;
        var v = stats.get(key);
        if (v instanceof Number n) return n.longValue();
        if (v instanceof String s && !s.isBlank()) {
            try {
                return Long.valueOf(s.trim());
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }

    private static Boolean booleanStat(Map<String, Object> stats, String key) {
        if (stats == null) return null;
        var v = stats.get(key);
        if (v instanceof Boolean b) return b;
        if (v instanceof String s && !s.isBlank()) {
            if ("true".equalsIgnoreCase(s.trim())) return Boolean.TRUE;
            if ("false".equalsIgnoreCase(s.trim())) return Boolean.FALSE;
        }
        return null;
    }

    static AsyncTaskData from(ToolCallAsyncTask task) {
        var data = new AsyncTaskData();
        data.taskId = task.taskId();
        data.toolName = task.tool().getName();
        data.originalCall = task.originalCall();
        data.status = task.status();
        data.createdAtMs = task.createdAt().toEpochMilli();
        data.lastPolledAtMs = task.lastPolledAt() != null ? task.lastPolledAt().toEpochMilli() : null;
        data.pollCount = task.pollCount();
        data.lastMessage = task.lastResult() != null ? task.lastResult().getResult() : null;
        var stats = task.lastResult() != null ? task.lastResult().getStats() : null;
        data.sandboxTask = stats != null && Boolean.parseBoolean(String.valueOf(stats.get("sandboxTask")));
        data.sandboxTaskId = stats != null && stats.get("sandboxTaskId") != null
                ? String.valueOf(stats.get("sandboxTaskId")) : null;
        data.attempt = 1;
        data.applySandboxStats(stats);
        return data;
    }

    private static boolean isTerminalStatus(ToolCallResult.Status status) {
        return status == ToolCallResult.Status.COMPLETED || status == ToolCallResult.Status.FAILED;
    }

    public String taskId;
    public String toolName;
    public String sessionId;
    public FunctionCall originalCall;
    public ToolCallResult.Status status;
    public Long createdAtMs;
    public Long lastPolledAtMs;
    public int pollCount;
    public int consecutiveMisses;
    /** text of the last result; ToolCallResult itself is not JSON-friendly, so status + text are what survive the store */
    public String lastMessage;
    /** true when this task runs inside a sandbox runtime and must be polled through Sandbox.pollTask */
    public Boolean sandboxTask;
    /** runtime's own task id (only meaningful with sandboxTask); never shown to the agent */
    public String sandboxTaskId;
    /** set once the owning session has accepted the terminal notification; null means still owed */
    public Long notifiedAtMs;
    public int notifyAttempts;
    public Long lastNotifyAttemptAtMs;
    /** terminal sub-status when FAILED represents a cancellation (e.g. "cancelled") */
    public String taskStatus;
    public String sandboxId;
    public String jobState;
    public String errorCode;
    public Long requestedTimeoutMs;
    public Long effectiveTimeoutMs;
    public Long policyCapMs;
    public Long deadlineAtMs;
    public String logPath;
    public String checkpointPath;
    public Boolean checkpointExists;
    public String progressJson;
    public String tailExcerpt;
    public String parentJobId;
    public int attempt;
    public Long lastRenewedAtMs;
    public Boolean gracefulExit;
    public String resumeConfirmationState;
    public Long confirmationExpiresAtMs;
    public String resumedByJobId;

    void applySandboxStats(Map<String, Object> stats) {
        if (stats == null || stats.isEmpty()) return;
        var sid = stringStat(stats, "sandboxId");
        if (sid != null) sandboxId = sid;
        var js = stringStat(stats, "jobState");
        if (js != null) jobState = js;
        var ec = stringStat(stats, "errorCode");
        if (ec != null) errorCode = ec;
        var reqMs = longStat(stats, "requestedTimeoutMs");
        if (reqMs != null) requestedTimeoutMs = reqMs;
        var effMs = longStat(stats, "effectiveTimeoutMs");
        if (effMs != null) effectiveTimeoutMs = effMs;
        var capMs = longStat(stats, "policyCapMs");
        if (capMs != null) policyCapMs = capMs;
        var dlMs = longStat(stats, "deadlineAtMs");
        if (dlMs != null) deadlineAtMs = dlMs;
        var lp = stringStat(stats, "logPath");
        if (lp != null) logPath = lp;
        var cp = stringStat(stats, "checkpointPath");
        if (cp != null) checkpointPath = cp;
        var ce = booleanStat(stats, "checkpointExists");
        if (ce != null) checkpointExists = ce;
        var pj = stringStat(stats, "progressJson");
        if (pj != null) progressJson = pj;
        var te = stringStat(stats, "tailExcerpt");
        if (te != null) tailExcerpt = te;
        var pjid = stringStat(stats, "parentJobId");
        if (pjid != null) parentJobId = pjid;
        var ge = booleanStat(stats, "gracefulExit");
        if (ge != null) gracefulExit = ge;
        var ts = stringStat(stats, "taskStatus");
        if (ts != null) taskStatus = ts;
    }

    /** {@link #from} rebuilds the task facts only; who it belongs to and what it still owes carries over. */
    void inheritDelivery(AsyncTaskData previous) {
        sessionId = previous.sessionId;
        notifiedAtMs = previous.notifiedAtMs;
        notifyAttempts = previous.notifyAttempts;
        lastNotifyAttemptAtMs = previous.lastNotifyAttemptAtMs;
        sandboxTask = previous.sandboxTask;
        sandboxTaskId = previous.sandboxTaskId;
        taskStatus = previous.taskStatus;
        consecutiveMisses = previous.consecutiveMisses;
        sandboxId = previous.sandboxId;
        jobState = previous.jobState;
        errorCode = previous.errorCode;
        requestedTimeoutMs = previous.requestedTimeoutMs;
        effectiveTimeoutMs = previous.effectiveTimeoutMs;
        policyCapMs = previous.policyCapMs;
        deadlineAtMs = previous.deadlineAtMs;
        logPath = previous.logPath;
        checkpointPath = previous.checkpointPath;
        checkpointExists = previous.checkpointExists;
        progressJson = previous.progressJson;
        tailExcerpt = previous.tailExcerpt;
        parentJobId = previous.parentJobId;
        attempt = previous.attempt;
        lastRenewedAtMs = previous.lastRenewedAtMs;
        gracefulExit = previous.gracefulExit;
        resumeConfirmationState = previous.resumeConfirmationState;
        confirmationExpiresAtMs = previous.confirmationExpiresAtMs;
        resumedByJobId = previous.resumedByJobId;
    }

    ToolCallAsyncTask toTask(ToolCall tool) {
        return toTask(tool, false);
    }

    ToolCallAsyncTask toTask(ToolCall tool, boolean autoResumeEnabled) {
        return new ToolCallAsyncTask(
            taskId,
            tool,
            originalCall,
            status,
            Instant.ofEpochMilli(createdAtMs),
            lastPolledAtMs != null ? Instant.ofEpochMilli(lastPolledAtMs) : null,
            pollCount,
            restoredResult(autoResumeEnabled)
        );
    }

    ToolCallResult restoredResult() {
        return restoredResult(false);
    }

    ToolCallResult restoredResult(boolean autoResumeEnabled) {
        var rawMessage = lastMessage != null ? lastMessage : "";
        if (status == null) return ToolCallResult.pending(taskId, rawMessage);
        var message = isTerminalStatus(status)
                ? BudgetExhaustedResultFormatter.appendContract(rawMessage, this, autoResumeEnabled)
                : rawMessage;
        var result = switch (status) {
            case COMPLETED -> ToolCallResult.completed(message);
            case FAILED -> ToolCallResult.failed(message);
            case WAITING_FOR_INPUT -> ToolCallResult.waitingForInput(taskId, message);
            default -> ToolCallResult.pending(taskId, message);
        };
        if (taskStatus != null && !taskStatus.isBlank()) {
            result.withStats("taskStatus", taskStatus);
        }
        if (sandboxId != null) result.withStats("sandboxId", sandboxId);
        if (jobState != null) result.withStats("jobState", jobState);
        if (errorCode != null) result.withStats("errorCode", errorCode);
        if (effectiveTimeoutMs != null) result.withStats("effectiveTimeoutMs", effectiveTimeoutMs);
        if (policyCapMs != null) result.withStats("policyCapMs", policyCapMs);
        if (deadlineAtMs != null) result.withStats("deadlineAtMs", deadlineAtMs);
        if (logPath != null) result.withStats("logPath", logPath);
        if (checkpointPath != null) result.withStats("checkpointPath", checkpointPath);
        if (checkpointExists != null) result.withStats("checkpointExists", checkpointExists);
        if (progressJson != null) result.withStats("progressJson", progressJson);
        if (tailExcerpt != null) result.withStats("tailExcerpt", tailExcerpt);
        if (gracefulExit != null) result.withStats("gracefulExit", gracefulExit);
        if (resumeConfirmationState != null) result.withStats("resumeConfirmationState", resumeConfirmationState);
        return result;
    }
}

