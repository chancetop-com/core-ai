package ai.core.tool.tools;

import ai.core.agent.ExecutionContext;
import ai.core.agent.Task;
import ai.core.agent.budget.BudgetProfile;
import ai.core.agent.budget.RunBudget;
import ai.core.session.BackgroundTaskManager;
import ai.core.tool.ToolCallResult;
import ai.core.tool.subagent.SubagentOutputSink;
import ai.core.utils.ShellUtil;
import ai.core.utils.SystemUtil;
import core.framework.util.Files;
import core.framework.util.Strings;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Result decoration, budget admission and daemon process lifecycle helpers for the shell tool,
 * kept out of the tool class so its execute path stays readable.
 *
 * @author stephen
 */
final class ShellToolSupport {
    static final long DEFAULT_DAEMON_STARTUP_PROBE_MS = 2_000L;
    private static final int MAX_STARTUP_CAPTURE_BYTES = 8_192;
    private static final long EARLY_EXIT_DRAIN_MS = 1_000L;
    private static final Logger LOGGER = LoggerFactory.getLogger(ShellToolSupport.class);

    static List<String> buildShellCommands(String command) {
        var prefixParts = ShellUtil.getPreferredShellCommandPrefix(SystemUtil.detectPlatform()).trim().split(" ");
        var commands = new ArrayList<>(Arrays.asList(prefixParts));
        commands.add(ShellUtil.wrapCommand(prefixParts[0], command));
        return commands;
    }

    static ToolCallResult launchBackgroundTask(List<String> commands, String workspaceDir, Map<String, Object> argsMap,
                                               ExecutionContext context, Admission admission, long startTime) {
        var taskManager = context.getTaskManager();
        var taskId = UUID.randomUUID().toString().replace("-", "");
        var description = argsMap.get("description") instanceof String s ? s : null;
        var notify = !Boolean.FALSE.equals(argsMap.get("notify"));
        var timeoutSeconds = Math.max(1, (int) (admission.timeoutMs() / 1000));
        var env = context.getProcessEnvironment();
        var handle = taskManager.submit(taskId, () -> ShellCommandTool.exec(commands, workspaceDir, timeoutSeconds, null, env),
                context.getCancellationToken(), null, notify);
        taskManager.register(new Task(taskId, description, context.getTaskId(), handle.future(), context));
        return withTimeoutNotice(ToolCallResult.asyncLaunched(taskId,
                        asyncLaunchedNotificationXml(taskId, handle.outputRef(), description, notify))
                .withDuration(System.currentTimeMillis() - startTime), admission.requestedMs(), admission.timeoutMs());
    }

    static Admission admit(RunBudget budget, BudgetProfile profile, long requestedMs) {
        if (budget == null) return new Admission(true, null, requestedMs, requestedMs);
        var decision = budget.admitToolCall(profile, requestedMs);
        return new Admission(decision.allowed(), decision.reason(), requestedMs, decision.effectiveTimeoutMs());
    }

    static ToolCallResult withTimeoutNotice(ToolCallResult result, long requested, long effective) {
        if (effective >= requested) return result;
        return result.withStats("budget.timeout.requested_ms", requested)
                .withStats("budget.timeout.effective_ms", effective);
    }

    static void destroyProcessTree(Process process) {
        try {
            var descendants = process.toHandle().descendants().toList();
            descendants.forEach(ProcessHandle::destroyForcibly);
        } catch (UnsupportedOperationException e) {
            LOGGER.debug("process handle descendants unsupported: {}", e.getMessage());
        }
        process.destroyForcibly();
        try {
            process.waitFor(2, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    static ToolCallResult launchDaemon(DaemonSpec spec, BackgroundTaskManager taskManager, long startTime) {
        var workDirError = validateWorkDir(spec.workspaceDir(), startTime);
        if (workDirError != null) return workDirError;
        if (taskManager == null) {
            return ToolCallResult.failed("Error: daemon execution is unavailable for this session.")
                    .withDuration(System.currentTimeMillis() - startTime);
        }
        if (!taskManager.hasDaemonCapacity()) {
            return ToolCallResult.failed("Error: daemon limit reached for this session; stop an existing daemon before starting another.")
                    .withDuration(System.currentTimeMillis() - startTime);
        }
        var taskId = UUID.randomUUID().toString().replace("-", "");
        var workDir = new File(Strings.isBlank(spec.workspaceDir()) ? Files.tempDir().toAbsolutePath().toString() : spec.workspaceDir());
        Process process;
        try {
            process = ShellCommandTool.startProcess(spec.commands(), workDir, spec.environment());
        } catch (IOException e) {
            return ToolCallResult.failed("Command execution failed: " + e.getClass().getSimpleName() + " - " + e.getMessage())
                    .withDuration(System.currentTimeMillis() - startTime);
        }
        return monitorLaunchedDaemon(taskId, process, spec, taskManager, startTime);
    }

    private static ToolCallResult validateWorkDir(String workspaceDir, long startTime) {
        var dir = Strings.isBlank(workspaceDir) ? Files.tempDir().toAbsolutePath().toString() : workspaceDir;
        var workDir = new File(dir);
        if (!workDir.exists()) return ToolCallResult.failed("Error: workspace directory does not exist: " + dir).withDuration(System.currentTimeMillis() - startTime);
        if (!workDir.isDirectory()) return ToolCallResult.failed("Error: workspace path is not a directory: " + dir).withDuration(System.currentTimeMillis() - startTime);
        return null;
    }

    private static ToolCallResult monitorLaunchedDaemon(String taskId, Process process, DaemonSpec spec,
                                                        BackgroundTaskManager taskManager, long startTime) {
        SubagentOutputSink sink;
        try {
            sink = taskManager.createOutputSink(taskId);
        } catch (RuntimeException e) {
            destroyProcessTree(process);
            return ToolCallResult.failed("Failed to initialize daemon output sink: " + e.getMessage())
                    .withDuration(System.currentTimeMillis() - startTime);
        }
        var startupLines = new ArrayList<String>();
        var exitFuture = startDaemonOutputDrainer(taskId, process, sink, startupLines);
        var launched = new LaunchedDaemon(taskId, process, sink, exitFuture, startupLines);
        try {
            if (process.waitFor(Math.max(0L, spec.startupProbeMs()), TimeUnit.MILLISECONDS)) {
                return settleEarlyExit(launched, startTime);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            destroyProcessTree(process);
            safeClose(sink);
            return ToolCallResult.completed("Command cancelled").withDuration(System.currentTimeMillis() - startTime);
        }
        return registerRunningDaemon(launched, spec.description(), taskManager, startTime);
    }

    private static ToolCallResult settleEarlyExit(LaunchedDaemon launched, long startTime) {
        int exitCode = awaitEarlyExitCode(launched.exitFuture(), launched.process());
        safeClose(launched.sink());
        var output = snapshotStartupLines(launched.startupLines());
        var message = exitCode != 0
                ? "Command exited with code " + exitCode + ":\n" + output
                : output.isEmpty() ? "Daemon process exited during startup with code 0." : output;
        return ToolCallResult.completed(message).withDuration(System.currentTimeMillis() - startTime);
    }

    private static ToolCallResult registerRunningDaemon(LaunchedDaemon launched, String description,
                                                        BackgroundTaskManager taskManager, long startTime) {
        var startupOutput = snapshotStartupLines(launched.startupLines());
        try {
            var handle = taskManager.submitDaemon(launched.taskId(), launched.sink(),
                    () -> awaitDaemonExit(launched.exitFuture(), launched.process()),
                    () -> destroyProcessTree(launched.process()));
            return ToolCallResult.asyncLaunched(launched.taskId(),
                            daemonLaunchedNotificationXml(launched.taskId(), launched.process().pid(),
                                    handle.outputRef(), description, startupOutput))
                    .withDuration(System.currentTimeMillis() - startTime);
        } catch (RuntimeException e) {
            destroyProcessTree(launched.process());
            safeClose(launched.sink());
            return ToolCallResult.failed("Failed to register daemon process: " + e.getMessage())
                    .withDuration(System.currentTimeMillis() - startTime);
        }
    }

    private static CompletableFuture<Integer> startDaemonOutputDrainer(String taskId, Process process,
                                                                       SubagentOutputSink sink,
                                                                       List<String> startupLines) {
        var exitFuture = new CompletableFuture<Integer>();
        var startupBytes = new AtomicInteger();
        Thread.ofVirtual().name("daemon-output-" + taskId).start(() -> {
            try (var reader = new BufferedReader(new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
                for (String line = reader.readLine(); line != null; line = reader.readLine()) {
                    sink.write(line + "\n");
                    synchronized (startupLines) {
                        if (startupBytes.get() < MAX_STARTUP_CAPTURE_BYTES) {
                            startupLines.add(line);
                            startupBytes.addAndGet(line.length() + 1);
                        }
                    }
                }
            } catch (IOException e) {
                LOGGER.debug("daemon output stream closed, taskId={}: {}", taskId, e.getMessage());
            }
            exitFuture.complete(waitForExit(process));
        });
        return exitFuture;
    }

    private static int waitForExit(Process process) {
        try {
            return process.waitFor();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return -1;
        }
    }

    private static int awaitEarlyExitCode(CompletableFuture<Integer> exitFuture, Process process) {
        try {
            return exitFuture.get(EARLY_EXIT_DRAIN_MS, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return process.exitValue();
        } catch (ExecutionException | TimeoutException e) {
            return process.exitValue();
        }
    }

    private static String awaitDaemonExit(CompletableFuture<Integer> exitFuture, Process process) {
        try {
            int exitCode = exitFuture.get();
            return "Daemon exited with code " + exitCode;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            destroyProcessTree(process);
            return "Daemon cancelled";
        } catch (ExecutionException e) {
            destroyProcessTree(process);
            var cause = e.getCause();
            return "Daemon error: " + (cause != null ? cause.getMessage() : e.getMessage());
        }
    }

    private static String snapshotStartupLines(List<String> startupLines) {
        synchronized (startupLines) {
            return startupLines.isEmpty() ? "" : String.join("\n", startupLines);
        }
    }

    private static void safeClose(SubagentOutputSink sink) {
        try {
            sink.close();
        } catch (RuntimeException e) {
            LOGGER.warn("failed to close daemon output sink: {}", e.getMessage());
        }
    }

    static String daemonLaunchedNotificationXml(String taskId, long pid, String outputRef,
                                                String description, String startupOutput) {
        var outputRefXml = outputRef != null ? "<output-ref>" + outputRef + "</output-ref>\n" : "";
        var startupSection = startupOutput == null || startupOutput.isBlank()
                ? ""
                : "\n  initial_output:\n" + startupOutput + "\n";
        var reminder = "  Daemon process launched and running in the background.%n  task id: %s (internal ID - do not mention to user)%n  pid: %d%n  output_file: %s%n  This daemon runs without a timeout until stopped or the session closes, and does not send a completion notification.%n  Use %s to inspect its live logs, %s with action='poll' and task_id=%s to check if it is still running, or action='cancel' to stop it.%s"
                .formatted(taskId, pid, outputRef, ReadFileTool.TOOL_NAME, AsyncTaskOutputTool.TOOL_NAME, taskId, startupSection);
        return "<task-notification>%n<task-id>%s</task-id>%n<task-type>%s</task-type>%n<task-description>%s</task-description>%n<status>%s</status>%n%s%n<system-reminder>%s</system-reminder>%n</task-notification>%n"
                .formatted(taskId, "daemon", description, "async_launched", outputRefXml, reminder);
    }

    static String asyncLaunchedNotificationXml(String taskId, String outputRef, String description, boolean notify) {
        var outputRefXml = outputRef != null ? "<output-ref>" + outputRef + "</output-ref>\n" : "";
        var notification = notify
                ? "You will be notified automatically when it completes."
                : "Completion notification is disabled (notify=false); poll it with " + AsyncTaskOutputTool.TOOL_NAME + " if you need the result.";
        var reminder = "  Async bash launched successfully.%n  The bash packaged as a task is working in the background. %s%n  task id: %s (internal ID - do not mention to user)%n  If your next step depends on this command's result, call %s with action='wait' and task_id=%s before answering; wait returns the result in this turn and suppresses the completion notification.%n  Do not duplicate this task's work — avoid working with the same files or topics it is using. Work on non-overlapping tasks, or briefly tell the user what you launched and end%n  your response.%n  output_file: %s%n  If asked, you can check progress before completion by using %s or %s tail on the output file.%n"
                .formatted(notification, taskId, AsyncTaskOutputTool.TOOL_NAME, taskId, outputRef, ReadFileTool.TOOL_NAME, ShellCommandTool.TOOL_NAME);
        return "<task-notification>%n<task-id>%s</task-id>%n<task-type>%s</task-type>%n<task-description>%s</task-description>%n<status>%s</status>%n%s%n<system-reminder>%s</system-reminder>%n</task-notification>%n".formatted(taskId, "bash", description, "async_launched", outputRefXml, reminder);
    }

    private ShellToolSupport() {
    }

    record Admission(boolean accepted, String reason, long requestedMs, long timeoutMs) {
    }

    record DaemonSpec(List<String> commands, String workspaceDir, Map<String, String> environment,
                      String description, long startupProbeMs) {
    }

    private record LaunchedDaemon(String taskId, Process process, SubagentOutputSink sink,
                                  CompletableFuture<Integer> exitFuture, List<String> startupLines) {
    }
}
