package ai.core.server.asynctask;

import ai.core.tool.ToolCallAsyncTask;
import ai.core.tool.ToolCallResult;

import java.util.Map;

/**
 * Formats terminal async-task XML notifications injected back into the owning agent session,
 * including long-running sandbox job metadata, progress, checkpoint paths, and D2 confirmation hints.
 *
 * @author stephen
 */
final class AsyncTaskNotificationFormatter {
    private static final int MAX_RESULT_LENGTH = 30_000;
    private static final int MAX_TAIL_EXCERPT_LENGTH = 4_000;

    static String format(ToolCallAsyncTask task, String status, ToolCallResult result, boolean autoResumeEnabled) {
        var stats = result.getStats();
        var body = truncate(result.getResult());
        var payloadTag = "completed".equals(status) ? "result" : "error";
        var sb = new StringBuilder(512)
                .append("<task-notification>\n<task-id>").append(task.taskId())
                .append("</task-id>\n<tool>").append(task.tool().getName())
                .append("</tool>\n<status>").append(status).append("</status>\n");

        var jobState = stringStat(stats, "jobState");
        var errorCode = stringStat(stats, "errorCode");
        appendTag(sb, "job-state", jobState);
        appendTag(sb, "error-code", errorCode);

        long elapsedMs = task.createdAt() != null ? Math.max(0L, System.currentTimeMillis() - task.createdAt().toEpochMilli()) : 0L;
        if (elapsedMs > 0) sb.append("<elapsed-ms>").append(elapsedMs).append("</elapsed-ms>\n");
        appendObjTag(sb, "effective-timeout-ms", stats.get("effectiveTimeoutMs"));
        appendTag(sb, "progress", stringStat(stats, "progressJson"));

        var checkpointPath = stringStat(stats, "checkpointPath");
        var checkpointExists = stats.get("checkpointExists");
        appendTag(sb, "checkpoint-path", checkpointPath);
        appendObjTag(sb, "checkpoint-exists", checkpointExists);

        var logPath = stringStat(stats, "logPath");
        appendTag(sb, "log-path", logPath);
        appendTailExcerpt(sb, stringStat(stats, "tailExcerpt"));

        boolean budgetExhausted = "budget_exhausted".equals(status) || "BUDGET_EXHAUSTED".equalsIgnoreCase(jobState);
        if (budgetExhausted || errorCode != null) {
            boolean resumable = budgetExhausted || Boolean.TRUE.equals(checkpointExists);
            sb.append("<resumable>").append(resumable).append("</resumable>\n");
        }
        if (budgetExhausted) {
            sb.append("<require-user-confirmation>").append(!autoResumeEnabled).append("</require-user-confirmation>\n");
        }
        appendTag(sb, "next-action-hint", nextActionHint(status, jobState, errorCode, checkpointPath, logPath, autoResumeEnabled));
        sb.append('<').append(payloadTag).append('>').append(body).append("</").append(payloadTag)
                .append(">\n</task-notification>\n");
        return sb.toString();
    }

    static String stringStat(Map<String, Object> stats, String key) {
        if (stats == null) return null;
        var v = stats.get(key);
        if (v == null) return null;
        var s = String.valueOf(v);
        return s.isBlank() ? null : s;
    }

    private static void appendTag(StringBuilder sb, String tag, String value) {
        if (value != null) sb.append('<').append(tag).append('>').append(value).append("</").append(tag).append(">\n");
    }

    private static void appendObjTag(StringBuilder sb, String tag, Object value) {
        if (value != null) sb.append('<').append(tag).append('>').append(value).append("</").append(tag).append(">\n");
    }

    private static void appendTailExcerpt(StringBuilder sb, String tailExcerpt) {
        if (tailExcerpt == null) return;
        var clipped = tailExcerpt.length() > MAX_TAIL_EXCERPT_LENGTH
                ? tailExcerpt.substring(tailExcerpt.length() - MAX_TAIL_EXCERPT_LENGTH)
                : tailExcerpt;
        sb.append("<tail-excerpt>").append(clipped).append("</tail-excerpt>\n");
    }

    private static String nextActionHint(String status, String jobState, String errorCode,
                                         String checkpointPath, String logPath, boolean autoResumeEnabled) {
        if ("budget_exhausted".equals(status) || "BUDGET_EXHAUSTED".equalsIgnoreCase(jobState)) {
            if (!autoResumeEnabled) {
                return "Time budget exhausted (SIGTERM sent for checkpoint flush). Report current progress, "
                        + (checkpointPath != null ? "checkpoint_path=" + checkpointPath : "checkpoint status")
                        + ", and estimated remaining work to the user, and WAIT for explicit user confirmation before resuming. "
                        + "Do NOT automatically start a new background job in this turn.";
            }
            return "Time budget exhausted. Resume from " + (checkpointPath != null ? checkpointPath : "checkpoint") + ".";
        }
        if ("SANDBOX_TASK_LOST".equals(errorCode) || "LOST".equalsIgnoreCase(jobState)) {
            return "Sandbox became unreachable or restarted. Check whether checkpoint_path ("
                    + (checkpointPath != null ? checkpointPath : "n/a")
                    + ") survived before deciding whether to resume or restart.";
        }
        if ("cancelled".equals(status) || "JOB_CANCELLED".equals(errorCode)) {
            return "Job was gracefully stopped as requested. Check checkpoint_path if resumption is needed later.";
        }
        if (logPath != null && "failed".equals(status)) {
            return "Job failed. Inspect log_path (" + logPath + ") with read_file to diagnose the root cause before retrying.";
        }
        return null;
    }

    private static String truncate(String text) {
        if (text == null) return "";
        if (text.length() <= MAX_RESULT_LENGTH) return text;
        return text.substring(0, MAX_RESULT_LENGTH) + "\n\n[Output truncated: showing first " + MAX_RESULT_LENGTH + " characters]";
    }

    private AsyncTaskNotificationFormatter() {
    }
}
