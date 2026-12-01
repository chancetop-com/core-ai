package ai.core.tool;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * Coordinates async-task terminal announcements, state-change callbacks,
 * and budget-exhausted notifications for {@link ToolCallAsyncTaskManager}.
 *
 * @author stephen
 */
final class AsyncTaskNotifier {
    private static final Logger LOGGER = LoggerFactory.getLogger(AsyncTaskNotifier.class);

    private final List<ToolCallAsyncTaskManager.TerminalListener> terminalListeners = new CopyOnWriteArrayList<>();
    private final List<ToolCallAsyncTaskManager.TaskStateListener> stateListeners = new CopyOnWriteArrayList<>();
    private final List<ToolCallAsyncTaskManager.BudgetExhaustedListener> budgetListeners = new CopyOnWriteArrayList<>();
    private final Function<String, Optional<AsyncTaskData>> loader;
    private final Consumer<AsyncTaskData> saver;

    AsyncTaskNotifier(Function<String, Optional<AsyncTaskData>> loader,
                      Consumer<AsyncTaskData> saver) {
        this.loader = loader;
        this.saver = saver;
    }

    void addTerminalListener(ToolCallAsyncTaskManager.TerminalListener listener) {
        terminalListeners.add(listener);
    }

    void addTaskStateListener(ToolCallAsyncTaskManager.TaskStateListener listener) {
        stateListeners.add(listener);
    }

    void addBudgetExhaustedListener(ToolCallAsyncTaskManager.BudgetExhaustedListener listener) {
        budgetListeners.add(listener);
    }

    void announce(AsyncTaskData data, ToolCallAsyncTask task, ToolCallResult result) {
        data.notifyAttempts++;
        data.lastNotifyAttemptAtMs = System.currentTimeMillis();
        saver.accept(data);
        for (var listener : terminalListeners) {
            try {
                listener.onTerminal(data.sessionId, task, result);
            } catch (Exception e) {
                LOGGER.warn("async task listener failed, taskId={}", task.taskId(), e);
            }
        }
    }

    boolean retry(String taskId, boolean pending, Function<String, ToolCall> toolResolver, boolean autoResumeEnabled) {
        var dataOpt = loader.apply(taskId);
        if (dataOpt.isEmpty() || !pending) return false;
        var data = dataOpt.get();
        var tool = toolResolver.apply(data.toolName);
        if (tool == null) {
            LOGGER.warn("cannot re-announce async task {}: tool '{}' is not available", taskId, data.toolName);
            return false;
        }
        LOGGER.info("re-announcing async task notification, taskId={}, session={}, attempt={}",
                taskId, data.sessionId, data.notifyAttempts + 1);
        announce(data, data.toTask(tool, autoResumeEnabled), data.restoredResult(autoResumeEnabled));
        return true;
    }

    boolean markDelivered(String taskId) {
        synchronized (this) {
            var dataOpt = loader.apply(taskId);
            if (dataOpt.isEmpty()) return false;
            var data = dataOpt.get();
            if (data.notifiedAtMs != null) return false;
            data.notifiedAtMs = System.currentTimeMillis();
            saver.accept(data);
            return true;
        }
    }

    void reopen(String taskId) {
        synchronized (this) {
            var dataOpt = loader.apply(taskId);
            if (dataOpt.isEmpty()) return;
            var data = dataOpt.get();
            if (data.notifiedAtMs == null) return;
            data.notifiedAtMs = null;
            saver.accept(data);
        }
    }

    void abandon(String taskId) {
        if (markDelivered(taskId)) {
            LOGGER.warn("giving up on async task notification, taskId={}", taskId);
        }
    }

    void notifySaved(AsyncTaskData data) {
        for (var listener : stateListeners) {
            try {
                listener.onSaved(data);
            } catch (Exception e) {
                LOGGER.warn("task state listener failed on save, taskId={}", data.taskId, e);
            }
        }
    }

    void notifyDeleted(String taskId) {
        for (var listener : stateListeners) {
            try {
                listener.onDeleted(taskId);
            } catch (Exception e) {
                LOGGER.warn("task state listener failed on delete, taskId={}", taskId, e);
            }
        }
    }

    void notifyBudgetExhausted(AsyncTaskData data) {
        for (var listener : budgetListeners) {
            try {
                listener.onBudgetExhausted(data);
            } catch (Exception e) {
                LOGGER.warn("budget exhausted listener failed, taskId={}", data.taskId, e);
            }
        }
    }
}
