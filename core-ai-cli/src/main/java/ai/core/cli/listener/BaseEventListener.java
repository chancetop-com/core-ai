package ai.core.cli.listener;

import ai.core.api.server.session.AgentEventListener;
import ai.core.api.server.session.AgentSession;
import ai.core.api.server.session.ApprovalDecision;
import ai.core.api.server.session.BatchToolStartEvent;
import ai.core.api.server.session.ErrorEvent;
import ai.core.api.server.session.OnToolEvent;
import ai.core.api.server.session.PlanUpdateEvent;
import ai.core.api.server.session.ReasoningChunkEvent;
import ai.core.api.server.session.SessionStatus;
import ai.core.api.server.session.StatusChangeEvent;
import ai.core.api.server.session.TextChunkEvent;
import ai.core.api.server.session.ToolApprovalRequestEvent;
import ai.core.api.server.session.EnvironmentOutputChunkEvent;
import ai.core.api.server.session.ToolResultEvent;
import ai.core.api.server.session.ToolStartEvent;
import ai.core.api.server.session.TurnCompleteEvent;
import ai.core.api.server.session.TaskStatusEvent;
import ai.core.cli.ui.AnsiTheme;
import ai.core.cli.ui.ApprovalQuestion;
import ai.core.cli.ui.OutputPanel;
import ai.core.cli.ui.TerminalUI;
import ai.core.cli.ui.ThinkingSpinner;
import ai.core.tool.tools.AskUserTool;
import ai.core.tool.tools.TaskTool;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;

/**
 * A subagent task is known by the call that launches it until the launch result brings its task id, so {@code runTasks}
 * is keyed by the launching call id first and by the task id afterwards.
 *
 * @author stephen
 */
public class BaseEventListener implements AgentEventListener {
    protected final TerminalUI ui;
    protected final AgentSession session;
    protected final OutputPanel panel;
    protected volatile CompletableFuture<Void> turnFuture;
    protected final AtomicReference<TurnCompleteEvent> lastTurnComplete = new AtomicReference<>();
    private final Map<String, RuntimeTask> runTasks = new ConcurrentHashMap<>();
    private final Set<String> endedBeforeLaunchResult = ConcurrentHashMap.newKeySet();
    private final Set<String> batchCallIds = new HashSet<>();
    private boolean batchResultSeen = false;

    protected BaseEventListener(TerminalUI ui, AgentSession session) {
        this.ui = ui;
        this.session = session;
        this.panel = new OutputPanel(ui.getWriter(), ui.isAnsiSupported(), ui.isInteractive(), ui::getTerminalWidth);
    }

    public OutputPanel getPanel() {
        return panel;
    }

    public void prepareTurn() {
        turnFuture = new CompletableFuture<>();
        panel.beginTurn();
    }

    public void waitForTurn() {
        if (turnFuture != null) turnFuture.join();
    }

    @Override
    public void onTextChunk(TextChunkEvent event) {
        panel.streamText(event.chunk);
    }

    @Override
    public void onReasoningChunk(ReasoningChunkEvent event) {
        panel.streamReasoning(event.chunk);
    }

    @Override
    public void onBatchToolStart(BatchToolStartEvent event) {
        event.tools().forEach(ti -> batchCallIds.add(ti.callId()));
        batchResultSeen = false;

        var summary = event.tools().size() <= 2
                ? event.tools().stream().map(ti -> OutputPanel.formatToolSummary(ti.toolName(), ti.arguments(), null)).collect(Collectors.joining(", "))
                : compactSummary(event);

        if (event.taskId() != null) {
            increaseToolCallCount(event.taskId(), event.tools().size());
            if (isInBackgroundTask(event.taskId())) {
                return;
            }
            panel.batchStart(event.group(), summary, true);
        } else {
            panel.batchStart(event.group(), summary, false);
        }
    }

    private String compactSummary(BatchToolStartEvent event) {
        var counts = new LinkedHashMap<String, Integer>();
        for (var ti : event.tools()) {
            counts.merge(OutputPanel.convertToolName(ti.toolName()), 1, Integer::sum);
        }
        return counts.entrySet().stream()
                .map(e -> e.getKey() + "×" + e.getValue())
                .collect(Collectors.joining(", "));
    }

    @Override
    public void onToolStart(ToolStartEvent event) {
        if (batchCallIds.contains(event.callId)) {
            return;
        }
        boolean restartSpinner = !AskUserTool.TOOL_NAME.equals(event.toolName);
        var owner = owner(event.taskId, event.parentCallId);
        if (TaskTool.TOOL_NAME.equals(event.toolName)) {
            var background = Boolean.TRUE.equals(event.runInBackground) || isInBackgroundTask(owner);
            runTasks.put(event.callId, new RuntimeTask(System.currentTimeMillis(), background, 0));
        }
        if (owner == null) {
            panel.toolStart(event.toolName, event.arguments, event.diff, Boolean.FALSE, restartSpinner, event.model);
            return;
        }
        increaseToolCallCount(owner, 1);
        if (!isInBackgroundTask(owner)) {
            panel.toolStart(event.toolName, event.arguments, event.diff, Boolean.TRUE, restartSpinner, event.model);
        }
    }

    private String owner(String taskId, String parentCallId) {
        if (parentCallId != null && runTasks.containsKey(parentCallId)) return parentCallId;
        return taskId != null && runTasks.containsKey(taskId) ? taskId : null;
    }

    private boolean isInBackgroundTask(String owner) {
        return owner != null && Optional.ofNullable(runTasks.get(owner)).map(RuntimeTask::runInBackground).orElse(Boolean.FALSE);
    }

    public int getRunTasksCount() {
        return runTasks.size();
    }

    public int getRunTasksToolCount() {
        return runTasks.values().stream().mapToInt(t -> t.toolCallCount).sum();
    }

    @Override
    public void onToolResult(ToolResultEvent event) {
        var owner = owner(event.taskId, event.parentCallId);
        if (TaskTool.TOOL_NAME.equals(event.toolName)) {
            onTaskLaunchResult(event, isInBackgroundTask(owner));
        } else if (owner == null) {
            if (!batchResultSeen && batchCallIds.contains(event.callId)) {
                panel.toolResult(event.status, event.result);
                batchResultSeen = true;
            } else if (batchCallIds.contains(event.callId)) {
                panel.batchResult(event.status, event.result);
            } else {
                panel.toolResult(event.status, event.result);
            }
        } else if (!isInBackgroundTask(owner)) {
            // foreground task tools keep the spinner alive between their lines; a background task's
            // tools only tick the live counters and must never restart it
            panel.startSpinner();
        }
        batchCallIds.remove(event.callId);
    }

    private void onTaskLaunchResult(ToolResultEvent event, boolean silent) {
        var task = runTasks.remove(event.callId);
        if (task == null) return;
        if ("async_launched".equals(event.status)) {
            if (!endedBeforeLaunchResult.remove(event.taskId)) runTasks.put(event.taskId, task);
            if (!silent) panel.asyncTaskLaunched();
        } else if (!silent) {
            panel.toolResult(event.status, buildTaskDoneSummary(System.currentTimeMillis() - task.startTime, task.toolCallCount));
        }
    }

    @Override
    public void onEnvironmentOutput(EnvironmentOutputChunkEvent event) {
        panel.toolOutputChunk(event.chunk);
    }

    private void increaseToolCallCount(String owner, int count) {
        runTasks.computeIfPresent(owner, (_, task) -> task.withToolCalls(count));
    }

    private String buildTaskDoneSummary(long elapsedMs, int toolCallCount) {
        var sb = new StringBuilder(50);
        sb.append("Done | ").append(ThinkingSpinner.formatElapsed(elapsedMs));
        if (toolCallCount > 0) {
            sb.append(" | ").append(toolCallCount).append(toolCallCount == 1 ? " tool" : " tools");
        }
        return sb.toString();
    }

    @Override
    public void onToolApprovalRequest(ToolApprovalRequestEvent event) {
        var decision = ui.askPermission(ApprovalQuestion.of(event));
        if (decision != null) {
            session.approveToolCall(event.callId, decision);
            return;
        }
        // the asking agent was cancelled: close the request, then hand the interrupt back so its run ends
        Thread.interrupted();
        session.approveToolCall(event.callId, ApprovalDecision.DENY);
        Thread.currentThread().interrupt();
    }

    @Override
    public void onTurnComplete(TurnCompleteEvent event) {
        panel.endTurn();
        if (Boolean.TRUE.equals(event.cancelled)) {
            panel.cancelled();
            if (event.cancelDetail != null && !event.cancelDetail.isBlank()) {
                ui.printStreamingChunk("  " + AnsiTheme.WARNING + event.cancelDetail + AnsiTheme.RESET + "\n");
            }
        }
        if (Boolean.TRUE.equals(event.maxTurnsReached)) {
            panel.maxTurnsReached();
        }
        lastTurnComplete.set(event);
        printTurnSummary();

        // Background tasks keep working between turns. The animated spinner cannot stay alive
        // for them: the CLI returns to the interactive prompt, whose line the spinner's redraws
        // would erase (and jline would redraw it right back) — that is the reported flicker.
        // Report the task state once, statically, instead.
        int backgroundTasks = runningBackgroundTaskCount();
        if (backgroundTasks > 0) {
            panel.backgroundTasksRunning(backgroundTasks, getRunTasksToolCount());
        }

        if (turnFuture != null) turnFuture.complete(null);
    }

    @Override
    public void onTaskStatus(TaskStatusEvent event) {
        if (runTasks.remove(event.taskId) == null) endedBeforeLaunchResult.add(event.taskId);
    }

    private int runningBackgroundTaskCount() {
        return (int) runTasks.values().stream().filter(RuntimeTask::runInBackground).count();
    }

    /**
     * True for tool events fired by tools running inside a background task. Those events stay
     * invisible in the CLI (they only tick the live counters), so they must not touch the
     * spinner: stopping/starting it around every background tool call makes the line blink.
     */
    protected boolean isBackgroundTaskTool(ToolStartEvent event) {
        return isInBackgroundTask(owner(event.taskId, event.parentCallId));
    }

    @Override
    public void onError(ErrorEvent event) {
        panel.error(event.message);
        if (turnFuture != null) turnFuture.complete(null);
    }

    @Override
    public void onStatusChange(StatusChangeEvent event) {
        if (event.status == SessionStatus.RUNNING) {
            // A task notification can start a turn without a preceding prepareTurn() from the
            // interactive sender thread; reset the panel per turn instead of per user message.
            panel.beginTurn();
            panel.startSpinner();
        }
    }

    protected void printTurnSummary() {
        long elapsed = panel.getSpinner().getElapsedMs();
        var event = lastTurnComplete.get();
        if (event != null && event.inputTokens != null && event.outputTokens != null) {
            panel.turnSummary(elapsed, event.inputTokens, event.outputTokens, null, event.costUsd);
        } else {
            panel.turnSummary(elapsed, null, null, null, null);
        }
    }

    @Override
    public void onOnTool(OnToolEvent event) {
        panel.startSpinner();
    }

    @Override
    public void onPlanUpdate(PlanUpdateEvent event) {
        panel.planUpdate(event.todos);
    }

    record RuntimeTask(long startTime, boolean runInBackground, int toolCallCount) {
        RuntimeTask withToolCalls(int count) {
            return new RuntimeTask(startTime, runInBackground, toolCallCount + count);
        }
    }
}
