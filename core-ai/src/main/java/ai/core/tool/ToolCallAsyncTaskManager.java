package ai.core.tool;

import ai.core.agent.ExecutionContext;
import ai.core.persistence.PersistenceProvider;
import ai.core.tool.tools.AsyncTaskOutputTool;
import ai.core.tool.wait.TaskCompletionRegistry;
import core.framework.json.JSON;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Registry of long-running tool calls: every {@code ToolCallResult.pending} a tool returns is stored
 * here by the executor (keyed by task id, tagged with the session that issued it), refreshed through
 * the tool's own {@code poll}, and kept after it turns terminal so a late poll still gets the answer.
 * Terminal transitions are announced to listeners — the server uses that to notify the owning session,
 * so an agent never has to sleep-poll a render or an assembly.
 *
 * @author stephen
 */
public class ToolCallAsyncTaskManager {
    public static final String RESUME_STATE_PENDING = "PENDING";
    public static final String RESUME_STATE_CONFIRMED = "CONFIRMED";
    public static final String RESUME_STATE_CONSUMED = "CONSUMED";
    public static final String RESUME_STATE_EXPIRED = "EXPIRED";
    public static final String JOB_STATE_BUDGET_EXHAUSTED = "BUDGET_EXHAUSTED";
    public static final String JOB_STATE_LOST = "LOST";
    public static final String JOB_STATE_CANCELLED = "CANCELLED";
    public static final String JOB_STATE_COMPLETED = "COMPLETED";
    public static final String JOB_STATE_FAILED = "FAILED";

    private static final Logger LOGGER = LoggerFactory.getLogger(ToolCallAsyncTaskManager.class);
    private static final String TASK_PREFIX = "async_task:";
    private static final String TASK_NOTIFICATION_TURN_KEY = ExecutionContext.INTERNAL_VARIABLE_PREFIX + "taskNotificationTurn";

    public static void setTaskNotificationTurn(ExecutionContext context, boolean active) {
        if (context == null) return;
        if (active) {
            context.getCustomVariables().put(TASK_NOTIFICATION_TURN_KEY, Boolean.TRUE);
        } else {
            context.getCustomVariables().remove(TASK_NOTIFICATION_TURN_KEY);
        }
    }

    public static boolean isTaskNotificationTurn(ExecutionContext context) {
        return context != null && Boolean.TRUE.equals(context.getCustomVariable(TASK_NOTIFICATION_TURN_KEY));
    }

    private static boolean isOpen(AsyncTaskData data) {
        return data.status == ToolCallResult.Status.PENDING || data.status == ToolCallResult.Status.WAITING_FOR_INPUT;
    }

    private static boolean isTerminal(AsyncTaskData data) {
        return data.status == ToolCallResult.Status.COMPLETED || data.status == ToolCallResult.Status.FAILED;
    }

    private static boolean isNotificationPending(AsyncTaskData data) {
        return data.sessionId != null && data.notifiedAtMs == null && isTerminal(data);
    }

    private final PersistenceProvider persistenceProvider;
    private final Map<String, ToolCall> toolRegistry = new HashMap<>();
    private final ManagedTaskCompletionBridge completionBridge = new ManagedTaskCompletionBridge();
    private final Map<String, Object> taskLocks = new ConcurrentHashMap<>();
    private final AsyncTaskNotifier notifier;
    private final ResumeConfirmationGuard resumeGuard;
    private final SandboxAsyncTaskRunner sandboxRunner;
    public volatile SandboxTaskPoller sandboxTaskPoller;
    public volatile SandboxTaskCanceller sandboxTaskCanceller;
    public volatile int sandboxLostPolls = 6;
    public volatile long waitPollIntervalMs = 500L;
    public volatile boolean autoResumeEnabled = false;
    public volatile long resumeConfirmationTtlMs = Duration.ofHours(24).toMillis();

    public ToolCallAsyncTaskManager(PersistenceProvider persistenceProvider) {
        this.persistenceProvider = persistenceProvider;
        this.notifier = new AsyncTaskNotifier(this::loadData, this::save);
        this.resumeGuard = new ResumeConfirmationGuard(persistenceProvider, this::taskLock, this::loadData, this::save);
        this.sandboxRunner = new SandboxAsyncTaskRunner(completionBridge, this::save, notifier::notifyBudgetExhausted);
    }

    public void registerTool(ToolCall tool) {
        toolRegistry.put(tool.getName(), tool);
    }

    public void registerTools(Iterable<ToolCall> tools) {
        for (var tool : tools) registerTool(tool);
    }

    public void addTerminalListener(TerminalListener listener) {
        notifier.addTerminalListener(listener);
    }

    public void addTaskStateListener(TaskStateListener listener) {
        notifier.addTaskStateListener(listener);
    }

    public void addBudgetExhaustedListener(BudgetExhaustedListener listener) {
        notifier.addBudgetExhaustedListener(listener);
    }

    public void storeTask(ToolCallAsyncTask task) {
        storeTask(task, null);
    }

    public void storeTask(ToolCallAsyncTask task, String sessionId) {
        var data = AsyncTaskData.from(task);
        data.sessionId = sessionId;
        if (Boolean.TRUE.equals(data.sandboxTask) && data.jobState == null) {
            data.jobState = "RUNNING";
        }
        save(data);
        completionBridge.register(task.taskId(), sessionId);
    }

    public Optional<TaskCompletionRegistry.Entry> findOrEnsureCompletion(String taskId, String ownerScope) {
        return loadData(taskId).flatMap(data -> completionBridge.findOrEnsure(data, isTerminal(data), ownerScope, autoResumeEnabled));
    }

    public void startWaitPolling(String taskId, TaskCompletionRegistry.Entry entry) {
        completionBridge.startPolling(taskId, entry, () -> pollTask(taskId), () -> waitPollIntervalMs);
    }

    public boolean hasTaskData(String taskId) {
        return loadData(taskId).isPresent();
    }

    public boolean isSandboxTask(String taskId) {
        var data = loadData(taskId).orElse(null);
        return data != null && Boolean.TRUE.equals(data.sandboxTask);
    }

    public Optional<AsyncTaskData> loadTaskData(String taskId) {
        return loadData(taskId);
    }

    public Optional<ToolCallAsyncTask> loadTask(String taskId) {
        return loadData(taskId).flatMap(data -> {
            var tool = resolveTool(data.toolName);
            if (tool == null) {
                LOGGER.warn("Tool not found in registry: {}", data.toolName);
                return Optional.empty();
            }
            return Optional.of(data.toTask(tool, autoResumeEnabled));
        });
    }

    public boolean isTaskTerminal(String taskId) {
        var data = loadData(taskId);
        return data.isPresent() && isTerminal(data.get());
    }

    public Optional<String> sessionIdOf(String taskId) {
        return loadData(taskId).map(data -> data.sessionId);
    }

    public void deleteTask(String taskId) {
        persistenceProvider.delete(List.of(TASK_PREFIX + taskId));
        taskLocks.remove(taskId);
        notifier.notifyDeleted(taskId);
        LOGGER.debug("Deleted async task: {}", taskId);
    }

    public List<String> listOpenTaskIds() {
        return listTasks().stream().filter(TaskSnapshot::open).map(TaskSnapshot::taskId).toList();
    }

    public List<String> listOpenSandboxTaskIds(String sessionId) {
        if (sessionId == null || sessionId.isBlank()) return List.of();
        return listTasks().stream()
                .filter(t -> t.open() && t.sandboxTask() && sessionId.equals(t.sessionId()))
                .map(TaskSnapshot::taskId)
                .toList();
    }

    public boolean hasOpenTaskForSession(String sessionId) {
        if (sessionId == null || sessionId.isBlank()) return false;
        return listTasks().stream().anyMatch(t -> t.open() && sessionId.equals(t.sessionId()));
    }

    public List<TaskSnapshot> listTasks() {
        var snapshots = new ArrayList<TaskSnapshot>();
        for (var entry : persistenceProvider.loadAll(TASK_PREFIX).entrySet()) {
            var json = entry.getValue();
            if (json == null || json.isBlank()) continue;
            var data = JSON.fromJSON(AsyncTaskData.class, json);
            snapshots.add(new TaskSnapshot(data.taskId, data.sessionId, data.status, isOpen(data),
                    isNotificationPending(data), data.notifyAttempts, data.lastNotifyAttemptAtMs,
                    Boolean.TRUE.equals(data.sandboxTask), data.deadlineAtMs, data.jobState,
                    data.progressJson, data.sandboxId, data.checkpointPath,
                    Boolean.TRUE.equals(data.checkpointExists), data.lastRenewedAtMs,
                    data.resumeConfirmationState));
        }
        return snapshots;
    }

    public int purgeTerminalOlderThan(Duration age) {
        var cutoff = Instant.now().minus(age).toEpochMilli();
        var stale = new ArrayList<String>();
        for (var entry : persistenceProvider.loadAll(TASK_PREFIX).entrySet()) {
            var json = entry.getValue();
            if (json == null || json.isBlank()) continue;
            var data = JSON.fromJSON(AsyncTaskData.class, json);
            var lastTouch = data.lastPolledAtMs != null ? data.lastPolledAtMs : data.createdAtMs;
            if (lastTouch != null && lastTouch <= cutoff && isTerminal(data)) stale.add(entry.getKey());
        }
        if (!stale.isEmpty()) persistenceProvider.delete(stale);
        return stale.size();
    }

    public void updateLastRenewedAt(String taskId, long renewedAtMs) {
        synchronized (taskLock(taskId)) {
            var dataOpt = loadData(taskId);
            if (dataOpt.isEmpty()) return;
            var data = dataOpt.get();
            data.lastRenewedAtMs = renewedAtMs;
            save(data);
        }
    }

    public void onUserMessage(String sessionId) {
        resumeGuard.onUserMessage(sessionId);
    }

    public Optional<String> checkBackgroundSubmissionGuard(String sessionId, boolean isTaskNotificationTurn,
                                                           String requestedResumeFrom, String commandOrScript) {
        return resumeGuard.checkSubmission(sessionId, isTaskNotificationTurn, requestedResumeFrom, commandOrScript, autoResumeEnabled);
    }

    public boolean consumeResumeConfirmation(String sessionId, String prevJobId, String newJobId) {
        return resumeGuard.consume(sessionId, prevJobId, newJobId);
    }

    public Optional<String> findConfirmedResumeTarget(String sessionId, String requestedResumeFrom, String commandOrScript) {
        return resumeGuard.findConfirmedTarget(sessionId, requestedResumeFrom, commandOrScript);
    }

    public ToolCallResult pollTask(String taskId) {
        synchronized (taskLock(taskId)) {
            return pollTaskLocked(taskId);
        }
    }

    private ToolCallResult pollTaskLocked(String taskId) {
        var dataOpt = loadData(taskId);
        if (dataOpt.isEmpty()) return ToolCallResult.failed("Task not found: " + taskId);
        var data = dataOpt.get();
        if (isTerminal(data)) {
            var restored = data.restoredResult(autoResumeEnabled).withToolName(data.toolName);
            completionBridge.complete(taskId, restored);
            return restored;
        }
        if (Boolean.TRUE.equals(data.sandboxTask)) return sandboxRunner.poll(this, data);
        var tool = resolveTool(data.toolName);
        if (tool == null) return ToolCallResult.failed("Tool not available for task " + taskId + ": " + data.toolName);
        if (tool instanceof AsyncTaskOutputTool) {
            LOGGER.warn("Dropping async task {}: stored tool '{}' does not support polling", taskId, data.toolName);
            deleteTask(taskId);
            var dropped = ToolCallResult.failed("Dropped task " + taskId + ": tool '" + data.toolName + "' does not support polling");
            completionBridge.complete(taskId, dropped);
            return dropped;
        }
        var task = data.toTask(tool);
        if (!task.isPending()) return ToolCallResult.failed("Task is not pending: " + taskId);
        try {
            var result = tool.poll(taskId);
            result.withToolName(tool.getName());
            var polled = task.withPolled(result);
            var updated = AsyncTaskData.from(polled);
            updated.inheritDelivery(data);
            if (!result.isTerminal()) {
                save(updated);
                return result;
            }
            completionBridge.complete(taskId, result);
            if (updated.sessionId == null || completionBridge.isNotificationSuppressed(taskId)) {
                updated.notifiedAtMs = System.currentTimeMillis();
                save(updated);
                return result;
            }
            notifier.announce(updated, polled, result);
            return result;
        } catch (Exception e) {
            LOGGER.warn("Error polling task {}: {}", taskId, e.getMessage(), e);
            return ToolCallResult.failed("Poll error: " + e.getMessage());
        }
    }

    void announceSandboxTerminal(AsyncTaskData data, ToolCallResult result) {
        if (completionBridge.isNotificationSuppressed(data.taskId)) {
            data.notifiedAtMs = System.currentTimeMillis();
            save(data);
            return;
        }
        var tool = resolveTool(data.toolName);
        if (tool == null || data.sessionId == null) {
            LOGGER.warn("cannot announce sandbox task {}, tool={}, session={}", data.taskId, data.toolName, data.sessionId);
            data.notifiedAtMs = System.currentTimeMillis();
            save(data);
            return;
        }
        notifier.announce(data, data.toTask(tool, autoResumeEnabled), result);
    }

    public ToolCallResult submitInput(String taskId, String input) {
        var dataOpt = loadData(taskId);
        if (dataOpt.isEmpty()) return ToolCallResult.failed("Task not found: " + taskId);
        if (Boolean.TRUE.equals(dataOpt.get().sandboxTask)) {
            return ToolCallResult.failed("SANDBOX_TASK_INPUT_UNSUPPORTED: sandbox tasks do not accept input");
        }
        var taskOpt = loadTask(taskId);
        if (taskOpt.isEmpty()) return ToolCallResult.failed("Task not found: " + taskId);
        var task = taskOpt.get();
        if (!task.isWaitingForInput()) return ToolCallResult.failed("Task is not waiting for input: " + taskId);
        try {
            var result = task.tool().submitInput(taskId, input);
            result.withToolName(task.tool().getName());
            if (result.isTerminal()) deleteTask(taskId);
            return result;
        } catch (Exception e) {
            LOGGER.error("Error submitting input for task {}: {}", taskId, e.getMessage(), e);
            deleteTask(taskId);
            return ToolCallResult.failed("Submit input error: " + e.getMessage());
        }
    }

    public ToolCallResult cancelTask(String taskId) {
        synchronized (taskLock(taskId)) {
            var dataOpt = loadData(taskId);
            if (dataOpt.isEmpty()) return ToolCallResult.failed("Task not found: " + taskId);
            var data = dataOpt.get();
            if (Boolean.TRUE.equals(data.sandboxTask)) return sandboxRunner.cancel(this, data);
            var taskOpt = loadTask(taskId);
            if (taskOpt.isEmpty()) return ToolCallResult.failed("Task not found: " + taskId);
            var task = taskOpt.get();
            try {
                var result = task.tool().cancel(taskId);
                deleteTask(taskId);
                completionBridge.complete(taskId, result);
                return result;
            } catch (UnsupportedOperationException e) {
                return ToolCallResult.failed("Tool does not support cancellation");
            } catch (Exception e) {
                LOGGER.error("Error cancelling task {}: {}", taskId, e.getMessage(), e);
                deleteTask(taskId);
                var failed = ToolCallResult.failed("Cancel error: " + e.getMessage());
                completionBridge.complete(taskId, failed);
                return failed;
            }
        }
    }

    public boolean retryNotification(String taskId) {
        var data = loadData(taskId).orElse(null);
        return data != null && notifier.retry(taskId, isNotificationPending(data), this::resolveTool, autoResumeEnabled);
    }

    public boolean markNotificationDelivered(String taskId) {
        return notifier.markDelivered(taskId);
    }

    public void reopenNotification(String taskId) {
        notifier.reopen(taskId);
    }

    public void abandonNotification(String taskId) {
        notifier.abandon(taskId);
    }

    protected ToolCall resolveTool(String toolName) {
        return toolRegistry.get(toolName);
    }

    private Object taskLock(String taskId) {
        return taskLocks.computeIfAbsent(taskId, key -> new Object());
    }

    private Optional<AsyncTaskData> loadData(String taskId) {
        return persistenceProvider.load(TASK_PREFIX + taskId).map(json -> JSON.fromJSON(AsyncTaskData.class, json));
    }

    private void save(AsyncTaskData data) {
        persistenceProvider.save(TASK_PREFIX + data.taskId, JSON.toJSON(data));
        notifier.notifySaved(data);
        LOGGER.debug("Stored async task: {} status={}", data.taskId, data.status);
    }

    public interface TerminalListener {
        void onTerminal(String sessionId, ToolCallAsyncTask task, ToolCallResult result);
    }

    public interface TaskStateListener {
        void onSaved(AsyncTaskData data);

        void onDeleted(String taskId);
    }

    public interface BudgetExhaustedListener {
        void onBudgetExhausted(AsyncTaskData data);
    }

    @FunctionalInterface
    public interface SandboxTaskPoller {
        ToolCallResult poll(String sessionId, String sandboxTaskId);
    }

    @FunctionalInterface
    public interface SandboxTaskCanceller {
        ToolCallResult cancel(String sessionId, String sandboxTaskId);
    }

    public record TaskSnapshot(String taskId, String sessionId, ToolCallResult.Status status, boolean open,
                               boolean notificationPending, int notifyAttempts, Long lastNotifyAttemptAtMs,
                               boolean sandboxTask, Long deadlineAtMs, String jobState, String progressJson,
                               String sandboxId, String checkpointPath, boolean checkpointExists,
                               Long lastRenewedAtMs, String resumeConfirmationState) {
    }
}
