package ai.core.tool;

import ai.core.agent.ExecutionContext;
import ai.core.agent.budget.BudgetProfile;
import ai.core.llm.domain.FunctionCall;
import ai.core.tool.tools.PythonScriptTool;
import ai.core.tool.tools.ShellCommandTool;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Shared guard & post-processing for sandbox long-running jobs on {@link ToolExecutor}:
 * B-3 resume confirmation guard + CAS consumption, and m-2 active-job sleep soft hints +
 * {@code SYNC_COMMAND_TIMEOUT} enrichment across both sandbox and local tool execution.
 *
 * @author stephen
 */
final class SandboxJobToolGuard {
    static final long ASYNC_SUBMIT_ADMISSION_MS = 10_000L;
    private static final Logger LOGGER = LoggerFactory.getLogger(SandboxJobToolGuard.class);
    private static final Pattern SLEEP_COMMAND_PATTERN = Pattern.compile("\\bsleep\\s+(\\d+)");

    private static volatile ToolExecutor.SleepPollListener sleepPollListener;

    static void setSleepPollListener(ToolExecutor.SleepPollListener listener) {
        sleepPollListener = listener;
    }

    static boolean isBackgroundSandboxSubmission(ToolCall tool, Map<String, Object> args) {
        if (args == null) return false;
        if (ShellCommandTool.TOOL_NAME.equals(tool.getName())) {
            return Boolean.TRUE.equals(args.get("run_in_background"));
        }
        if (PythonScriptTool.TOOL_NAME.equals(tool.getName())) {
            return Boolean.TRUE.equals(args.get("async"));
        }
        return false;
    }

    static ToolCallResult preExecuteSandbox(ToolCall tool, FunctionCall functionCall,
                                            Map<String, Object> args, ExecutionContext context) {
        var backgroundSubmit = isBackgroundSandboxSubmission(tool, args);
        if (backgroundSubmit) {
            var guardError = checkResumeConfirmation(args, context);
            if (guardError != null) return guardError;
        }
        var budget = context.getRunBudget();
        if (budget != null) {
            var profile = backgroundSubmit
                    ? BudgetProfile.cheap(ASYNC_SUBMIT_ADMISSION_MS)
                    : tool.budgetProfile(functionCall.function.arguments, context);
            var requested = backgroundSubmit
                    ? ASYNC_SUBMIT_ADMISSION_MS
                    : tool.getRequestedTimeoutMs(functionCall.function.arguments);
            var decision = budget.admitToolCall(profile, requested);
            if (!decision.allowed()) {
                return ToolCallResult.failed(decision.reason());
            }
        }
        return null;
    }

    static ToolCallResult postExecute(ToolCallResult result, ToolCall tool,
                                      Map<String, Object> args, ExecutionContext context) {
        consumeResumeConfirmationIfLaunched(result, tool, args, context);
        return applySyncTimeoutAndSleepHint(result, tool, args, context);
    }

    static ToolCallResult checkResumeConfirmation(Map<String, Object> args, ExecutionContext context) {
        var asyncTasks = context.getAsyncTaskManager();
        if (asyncTasks == null) return null;
        var resumeFrom = ToolCall.getStringValue(args, "resume_from");
        var commandOrScript = extractCommandOrScript(args);
        var guard = asyncTasks.checkBackgroundSubmissionGuard(
                context.getSessionId(), ToolCallAsyncTaskManager.isTaskNotificationTurn(context), resumeFrom, commandOrScript);
        if (guard.isEmpty()) return null;
        var msg = guard.get();
        var code = msg.contains(":") ? msg.substring(0, msg.indexOf(':')) : "RESUME_CONFIRMATION_REQUIRED";
        return ToolCallResult.failed(msg).withStats("errorCode", code);
    }

    static void consumeResumeConfirmationIfLaunched(ToolCallResult result, ToolCall tool,
                                                    Map<String, Object> args, ExecutionContext context) {
        if (!result.isPending() || result.getTaskId() == null) return;
        if (!isBackgroundSandboxSubmission(tool, args)) return;
        var asyncTasks = context.getAsyncTaskManager();
        if (asyncTasks == null || context.getSessionId() == null) return;
        var resumeFrom = ToolCall.getStringValue(args, "resume_from");
        var commandOrScript = extractCommandOrScript(args);
        asyncTasks.findConfirmedResumeTarget(context.getSessionId(), resumeFrom, commandOrScript)
                .ifPresent(prevId -> asyncTasks.consumeResumeConfirmation(context.getSessionId(), prevId, result.getTaskId()));
    }

    static ToolCallResult applySyncTimeoutAndSleepHint(ToolCallResult result, ToolCall tool,
                                                       Map<String, Object> args, ExecutionContext context) {
        if (isBackgroundSandboxSubmission(tool, args)) return result;
        boolean isBash = ShellCommandTool.TOOL_NAME.equals(tool.getName());
        boolean isPython = PythonScriptTool.TOOL_NAME.equals(tool.getName());
        if (!isBash && !isPython) return result;

        boolean timedOut = "timeout".equals(result.getStats().get("sandboxStatus"))
                || "SYNC_COMMAND_TIMEOUT".equals(result.getStats().get("errorCode"));
        var openJobs = openSandboxJobs(context);
        int sleepSeconds = isBash ? detectSleepSeconds(args) : -1;

        if (sleepSeconds >= 0 && !openJobs.isEmpty()) {
            notifySleepPoll(context.getSessionId(), openJobs, sleepSeconds, timedOut);
        }
        if (timedOut) {
            return enrichSyncTimeout(result, tool, args, openJobs);
        }
        if (sleepSeconds >= 0 && !openJobs.isEmpty() && result.isCompleted()) {
            var text = result.getResult() == null ? "" : result.getResult();
            result.withResult(text + "\n[Hint] Active background job(s) detected: " + openJobs
                    + ". Prefer async_task_output(action=\"poll\"|\"wait\") or finish this turn for automatic notification instead of bash sleep polling.");
        }
        return result;
    }

    private static ToolCallResult enrichSyncTimeout(ToolCallResult result, ToolCall tool,
                                                    Map<String, Object> args, List<String> openJobs) {
        result.withStats("errorCode", "SYNC_COMMAND_TIMEOUT");
        result.withStats("processState", "TERMINATED");
        var text = result.getResult() == null ? "" : result.getResult();
        if (!text.contains("SYNC_COMMAND_TIMEOUT")) {
            var effectiveLimit = resolveEffectiveSyncLimitMs(tool, args, result);
            var sb = new StringBuilder(256)
                    .append("SYNC_COMMAND_TIMEOUT (process_state=TERMINATED, effective_limit_ms=")
                    .append(effectiveLimit)
                    .append(", sync_max_ms=600000): ")
                    .append(text)
                    .append(timeoutGuidance(openJobs));
            result.withResult(sb.toString());
        } else if (!openJobs.isEmpty() && !text.contains("Active background job")) {
            result.withResult(text + activeJobsHint(openJobs));
        }
        return result;
    }

    private static String timeoutGuidance(List<String> openJobs) {
        if (!openJobs.isEmpty()) {
            return activeJobsHint(openJobs);
        }
        return "\n[Hint] Synchronous commands default to 120000ms (max 600000ms). For long-running work, resubmit with run_in_background=true (or async=true for Python).";
    }

    private static String activeJobsHint(List<String> openJobs) {
        return "\n[Hint] Active background job(s) detected: " + openJobs
                + ". Do NOT use bash sleep to poll active jobs; use async_task_output(action=\"poll\"|\"wait\") or finish this turn for automatic notification.";
    }

    private static List<String> openSandboxJobs(ExecutionContext context) {
        var asyncTasks = context.getAsyncTaskManager();
        if (asyncTasks == null || context.getSessionId() == null) return List.of();
        return asyncTasks.listOpenSandboxTaskIds(context.getSessionId());
    }

    private static int detectSleepSeconds(Map<String, Object> args) {
        var command = ToolCall.getStringValue(args, "command");
        if (command == null) return -1;
        var matcher = SLEEP_COMMAND_PATTERN.matcher(command);
        if (!matcher.find()) return -1;
        try {
            return Integer.parseInt(matcher.group(1));
        } catch (NumberFormatException ignored) {
            return 0;
        }
    }

    private static String extractCommandOrScript(Map<String, Object> args) {
        var value = ToolCall.getStringValue(args, "command");
        if (value == null) value = ToolCall.getStringValue(args, "code");
        if (value == null) value = ToolCall.getStringValue(args, "script_path");
        return value;
    }

    private static long resolveEffectiveSyncLimitMs(ToolCall tool, Map<String, Object> args, ToolCallResult result) {
        var stat = result.getStats().get("effectiveTimeoutMs");
        if (stat instanceof Number n && n.longValue() > 0) return n.longValue();
        if (args != null) {
            var timeout = args.get("timeout");
            if (timeout instanceof Number n && n.longValue() > 0) return Math.min(600_000L, n.longValue());
            var timeoutMs = args.get("timeout_ms");
            if (timeoutMs instanceof Number n && n.longValue() > 0) return Math.min(600_000L, n.longValue());
        }
        return PythonScriptTool.TOOL_NAME.equals(tool.getName()) ? 60_000L : 120_000L;
    }

    private static void notifySleepPoll(String sessionId, List<String> openJobs, int sleepSeconds, boolean timedOut) {
        var listener = sleepPollListener;
        if (listener == null) return;
        try {
            listener.onSleepPollDetected(sessionId, openJobs, sleepSeconds, timedOut);
        } catch (RuntimeException e) {
            LOGGER.debug("sleep poll listener failed, sessionId={}", sessionId, e);
        }
    }

    private SandboxJobToolGuard() {
    }
}
