package ai.core.tool;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Locale;

/**
 * Formats the agent-visible resume contract block appended to terminal
 * {@code BUDGET_EXHAUSTED} sandbox job results so polling and waiting paths
 * receive the same D2 confirmation contract as push notifications.
 *
 * @author stephen
 */
final class BudgetExhaustedResultFormatter {
    static final String BLOCK_MARKER = "[job-state] BUDGET_EXHAUSTED";
    static final int MAX_PROGRESS_LENGTH = 2000;
    private static final String DEFAULT_ERROR_CODE = "JOB_BUDGET_EXHAUSTED";
    private static final String WAIT_CONFIRMATION_ACTION =
            "Report the progress above and the checkpoint path to the user, "
                    + "then WAIT for explicit user confirmation before resuming. "
                    + "Do not start a new job automatically.";

    static String appendContract(String baseResult, AsyncTaskData data, boolean autoResumeEnabled) {
        var base = baseResult == null ? "" : baseResult;
        if (data == null || !ToolCallAsyncTaskManager.JOB_STATE_BUDGET_EXHAUSTED.equals(data.jobState)) {
            return base;
        }
        if (base.contains(BLOCK_MARKER)) {
            return base;
        }
        var block = formatBlock(data, autoResumeEnabled);
        if (base.isBlank()) {
            return block;
        }
        if (base.endsWith("\n\n")) {
            return base + block;
        }
        if (base.endsWith("\n")) {
            return base + '\n' + block;
        }
        return base + "\n\n" + block;
    }

    private static String formatBlock(AsyncTaskData data, boolean autoResumeEnabled) {
        var sb = new StringBuilder(512);
        var errorCode = isPresent(data.errorCode) ? data.errorCode : DEFAULT_ERROR_CODE;
        sb.append(BLOCK_MARKER).append("\n[error-code] ").append(errorCode);
        appendProgress(sb, data.progressJson);
        appendCheckpoint(sb, data.checkpointPath, data.checkpointExists);
        sb.append("\n[resumable] true\n[resume-confirmation] ")
                .append(formatConfirmation(data, autoResumeEnabled))
                .append("\n[next-action] ")
                .append(formatNextAction(data, autoResumeEnabled));
        return sb.toString();
    }

    private static void appendProgress(StringBuilder sb, String progressJson) {
        if (!isPresent(progressJson)) return;
        var trimmed = progressJson.trim();
        sb.append("\n[progress] ");
        if (trimmed.length() > MAX_PROGRESS_LENGTH) {
            sb.append(trimmed, 0, MAX_PROGRESS_LENGTH).append("... (truncated)");
        } else {
            sb.append(trimmed);
        }
    }

    private static void appendCheckpoint(StringBuilder sb, String checkpointPath, Boolean checkpointExists) {
        sb.append("\n[checkpoint] ");
        if (!isPresent(checkpointPath)) {
            sb.append("not provided");
            return;
        }
        sb.append(checkpointPath);
        if (checkpointExists != null) {
            sb.append(" (exists=").append(checkpointExists).append(')');
        }
    }

    private static String formatConfirmation(AsyncTaskData data, boolean autoResumeEnabled) {
        if (autoResumeEnabled) {
            return "not-required (auto-resume enabled)";
        }
        var state = data.resumeConfirmationState;
        if (!isPresent(state) || ToolCallAsyncTaskManager.RESUME_STATE_PENDING.equalsIgnoreCase(state)) {
            return withTimestamp("required", "expires-at", data.confirmationExpiresAtMs);
        }
        if (ToolCallAsyncTaskManager.RESUME_STATE_CONFIRMED.equalsIgnoreCase(state)) {
            return withTimestamp("confirmed", "expires-at", data.confirmationExpiresAtMs);
        }
        if (ToolCallAsyncTaskManager.RESUME_STATE_CONSUMED.equalsIgnoreCase(state)) {
            return isPresent(data.resumedByJobId)
                    ? "consumed (resumed-by=" + data.resumedByJobId + ")"
                    : "consumed";
        }
        if (ToolCallAsyncTaskManager.RESUME_STATE_EXPIRED.equalsIgnoreCase(state)) {
            return withTimestamp("expired", "expired-at", data.confirmationExpiresAtMs);
        }
        return state.toLowerCase(Locale.ROOT);
    }

    private static String formatNextAction(AsyncTaskData data, boolean autoResumeEnabled) {
        if (autoResumeEnabled) {
            return isPresent(data.checkpointPath)
                    ? "Auto-resume is enabled. You may resume the job from checkpoint " + data.checkpointPath + "."
                    : "Auto-resume is enabled. You may resume the job from its checkpoint.";
        }
        var state = data.resumeConfirmationState;
        if (!isPresent(state) || ToolCallAsyncTaskManager.RESUME_STATE_PENDING.equalsIgnoreCase(state)) {
            return WAIT_CONFIRMATION_ACTION;
        }
        if (ToolCallAsyncTaskManager.RESUME_STATE_CONFIRMED.equalsIgnoreCase(state)) {
            return "User confirmation has been recorded. You may resume the job from the checkpoint path above.";
        }
        if (ToolCallAsyncTaskManager.RESUME_STATE_CONSUMED.equalsIgnoreCase(state)) {
            return isPresent(data.resumedByJobId)
                    ? "This job has already been resumed by " + data.resumedByJobId + ". Track that job instead of starting another resume."
                    : "This job's resume confirmation has already been consumed. Do not start a duplicate resume.";
        }
        if (ToolCallAsyncTaskManager.RESUME_STATE_EXPIRED.equalsIgnoreCase(state)) {
            return "The resume confirmation window has expired. Verify whether the checkpoint file still exists and ask the user for confirmation before starting a fresh or resumed run.";
        }
        return WAIT_CONFIRMATION_ACTION;
    }

    private static String withTimestamp(String label, String key, Long epochMs) {
        if (epochMs == null) return label;
        var iso = Instant.ofEpochMilli(epochMs).truncatedTo(ChronoUnit.SECONDS).toString();
        return label + " (" + key + "=" + iso + ")";
    }

    private static boolean isPresent(String value) {
        return value != null && !value.isBlank();
    }

    private BudgetExhaustedResultFormatter() {
    }
}
