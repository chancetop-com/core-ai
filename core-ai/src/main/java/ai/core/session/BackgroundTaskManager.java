package ai.core.session;

import ai.core.agent.CancellationToken;
import ai.core.agent.Task;
import ai.core.api.server.session.AgentEvent;
import ai.core.api.server.session.TaskStatusEvent;
import ai.core.session.lifecycle.TaskRunCoordinator;
import ai.core.session.lifecycle.TaskRunOutcome;
import ai.core.tool.ToolCallResult;
import ai.core.tool.async.AsyncToolTaskExecutor;
import ai.core.tool.wait.TaskCompletionRegistry;
import ai.core.tool.wait.TaskRef;
import ai.core.tool.subagent.SubagentOutputSinkFactory;
import io.opentelemetry.context.Context;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.function.Supplier;

public class BackgroundTaskManager {

    private static final Logger LOGGER = LoggerFactory.getLogger(BackgroundTaskManager.class);

    private static final int MAX_TERMINAL_TASKS = 100;

    private static volatile int maxTasksPerSession = 5;

    public static void configureMaxTasks(int max) {
        maxTasksPerSession = max > 0 ? max : 5;
    }

    private static TaskRunOutcome outcomeOfStatus(String status) {
        if ("completed".equals(status)) return TaskRunOutcome.RETURNED;
        if ("cancelled".equals(status)) return TaskRunOutcome.CANCELLED;
        return TaskRunOutcome.FAILED;
    }

    private static SharedTaskState newSharedState(TaskRunCoordinator taskRuns, BackgroundTaskStore taskStore) {
        return new SharedTaskState(new ConcurrentHashMap<>(), new ConsumedTasks(),
                new TaskCompletionRegistry("background", null), taskRuns, new AtomicInteger(),
                new BackgroundTaskPersistence(taskStore));
    }

    private final List<Task> tasks = new CopyOnWriteArrayList<>();
    private final Map<String, RunningTask> runningTasks = new ConcurrentHashMap<>();
    private final Map<String, TerminalTask> terminalTasks;
    private final ConsumedTasks consumedTasks;
    private final TaskCompletionRegistry completions;
    private final SessionCommandQueue commandQueue;
    private final SubagentOutputSinkFactory sinkFactory;
    private final ExecutorService executor;
    private final String sessionId;
    private final Consumer<AgentEvent> dispatcher;
    private final TaskRunCoordinator taskRuns;
    private final AtomicInteger activeTaskCount;
    private final BackgroundTaskPersistence persistence;

    public BackgroundTaskManager(SessionCommandQueue commandQueue, SubagentOutputSinkFactory sinkFactory, String sessionId, Consumer<AgentEvent> dispatcher) {
        this(commandQueue, sinkFactory, sessionId, dispatcher, AsyncToolTaskExecutor.getInstance().getExecutor(), newSharedState(null, null));
    }

    public BackgroundTaskManager(SessionCommandQueue commandQueue, SubagentOutputSinkFactory sinkFactory, String sessionId,
                                 Consumer<AgentEvent> dispatcher, TaskRunCoordinator taskRuns) {
        this(commandQueue, sinkFactory, sessionId, dispatcher, AsyncToolTaskExecutor.getInstance().getExecutor(), newSharedState(taskRuns, null));
    }

    public BackgroundTaskManager(SessionCommandQueue commandQueue, SubagentOutputSinkFactory sinkFactory, String sessionId,
                                 Consumer<AgentEvent> dispatcher, TaskRunCoordinator taskRuns, BackgroundTaskStore taskStore) {
        this(commandQueue, sinkFactory, sessionId, dispatcher, AsyncToolTaskExecutor.getInstance().getExecutor(), newSharedState(taskRuns, taskStore));
    }

    BackgroundTaskManager(SessionCommandQueue commandQueue, SubagentOutputSinkFactory sinkFactory, String sessionId, Consumer<AgentEvent> dispatcher, ExecutorService executor) {
        this(commandQueue, sinkFactory, sessionId, dispatcher, executor, newSharedState(null, null));
    }

    BackgroundTaskManager(SessionCommandQueue commandQueue, SubagentOutputSinkFactory sinkFactory, String sessionId,
                          Consumer<AgentEvent> dispatcher, ExecutorService executor, SharedTaskState sharedState) {
        this.commandQueue = commandQueue;
        this.sinkFactory = sinkFactory;
        this.sessionId = sessionId;
        this.dispatcher = dispatcher;
        this.executor = executor;
        this.terminalTasks = sharedState.terminalTasks();
        this.consumedTasks = sharedState.consumedTasks();
        this.completions = sharedState.completions();
        this.taskRuns = sharedState.taskRuns();
        this.activeTaskCount = sharedState.activeTaskCount();
        this.persistence = sharedState.persistence();
        commandQueue.setTaskNotificationFilter(this::isNotificationSuperseded);
        commandQueue.setNotificationDroppedListener((taskId, generation) -> {
            if (taskRuns != null) taskRuns.notificationDropped(taskId, generation);
        });
    }

    public TaskHandle submit(String taskId, Supplier<String> agentRunner, CancellationToken token) {
        return submit(taskId, agentRunner, token, null, true);
    }

    /** onNeverStarted releases caller state when the task is cancelled before its runnable begins. */
    public TaskHandle submit(String taskId, Supplier<String> agentRunner, CancellationToken token, Runnable onNeverStarted) {
        return submit(taskId, agentRunner, token, onNeverStarted, true);
    }

    /**
     * @param notify whether the terminal state should start a notification turn. Fire-and-forget
     *               side effects can opt out and still be polled through async_task_output.
     */
    @SuppressWarnings("PMD.UseTryWithResources")
    public TaskHandle submit(String taskId, Supplier<String> agentRunner, CancellationToken token, Runnable onNeverStarted, boolean notify) {
        LOGGER.debug("submitting background task, taskId={}", taskId);
        if (activeTaskCount.get() >= maxTasksPerSession) {
            throw new IllegalStateException("background task limit reached (" + maxTasksPerSession + ")");
        }
        // A reused id must not answer with the previous run's result while the new one starts.
        terminalTasks.remove(taskId);
        var sink = sinkFactory.create(taskId);
        var outputRef = sink.getReference();
        // Both registrations precede the executor submit: a waiter can never miss a completion, and
        // the worker always observes its running entry (a later order could leave a stale entry).
        var completion = completions.register(taskId, sessionId);
        var running = new RunningTask(outputRef, onNeverStarted, notify, completion);
        activeTaskCount.incrementAndGet();
        persistence.recordRunning(taskId, sessionId, outputRef);
        if (taskRuns != null) taskRuns.taskLaunched(taskId, completion.ref().generation());
        // From here on another thread can cancel the task, even before its future exists. The launch is on
        // record by now, so the terminal state such a cancel publishes is never overwritten by it.
        runningTasks.put(taskId, running);
        var otelContext = Context.current();
        var future = submitTask(taskId, running, () -> {
            if (!running.claimStart()) return;
            var scope = otelContext.makeCurrent();
            try {
                var runResult = BackgroundTaskRunner.run(agentRunner, sink, taskId);
                LOGGER.debug("background task finished, taskId={}, status={}", taskId, runResult.status());
                notifyTerminal(taskId, runResult.status(), runResult.result(), runResult.error(), running);
            } finally {
                scope.close();
            }
        });
        running.attachFuture(future);
        if (token != null) {
            token.onCancel(() -> {
                LOGGER.debug("token cancelled for background task, taskId={}", taskId);
                cancelRunning(taskId, running);
            });
        }
        return new TaskHandle(outputRef, future);
    }

    private Future<?> submitTask(String taskId, RunningTask running, Runnable work) {
        try {
            return executor.submit(work);
        } catch (RuntimeException e) {
            // a cancel that came first has already settled the task
            if (running.notified.compareAndSet(false, true)) {
                if (taskRuns != null) {
                    taskRuns.taskSettled(taskId, running.completion.ref().generation(), TaskRunOutcome.FAILED, false, "task_not_started");
                }
                endRunning(taskId, running);
            }
            throw e;
        }
    }

    public void register(Task task) {
        LOGGER.debug("registering task, taskId={}", task.taskId);
        tasks.add(task);
    }

    /**
     * Cancels a running background task by task id, notifying the session so the
     * main agent learns about the cancellation.
     *
     * @return true if the task was found and cancelled, false if it is not running
     */
    public boolean cancel(String taskId) {
        var running = runningTasks.get(taskId);
        if (running == null) {
            return false;
        }
        LOGGER.debug("cancelling background task, taskId={}", taskId);
        return cancelRunning(taskId, running);
    }

    public boolean isRunning(String taskId) {
        return runningTasks.containsKey(taskId);
    }

    public boolean hasRunningTasks() {
        return activeTaskCount.get() > 0;
    }

    public int runningTaskCount() {
        return activeTaskCount.get();
    }

    public boolean hasTask(String taskId) {
        return runningTasks.containsKey(taskId) || terminalTasks.containsKey(taskId)
                || persistence.hasStored(sessionId, taskId);
    }

    /** A fast status read for a background task; the terminal result stays available for later readers. */
    public ToolCallResult pollTask(String taskId) {
        boolean running = runningTasks.containsKey(taskId);
        var terminal = terminalTasks.get(taskId);
        if (terminal != null) return terminal.toResult();
        if (running) return ToolCallResult.pending(taskId, "Background task is still running");
        return persistence.pollStored(sessionId, taskId)
                .orElseGet(() -> ToolCallResult.failed("Task not found: " + taskId));
    }

    /**
     * Blocks until the task reaches a terminal state or the timeout expires. The caller consumes the
     * result, so its completion notification is suppressed when the session drains the queue.
     */
    public ToolCallResult awaitTask(String taskId, long timeoutMs) {
        var running = runningTasks.get(taskId);
        var terminal = terminalTasks.get(taskId);
        if (terminal != null) return terminal.toResult();
        if (running == null) return ToolCallResult.failed("Task not found: " + taskId);
        var future = running.future;
        if (future == null) return ToolCallResult.pending(taskId, "Background task is starting");
        try {
            future.get(timeoutMs, TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            return ToolCallResult.pending(taskId, "Background task is still running after " + timeoutMs + "ms");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return ToolCallResult.failed("Wait for task interrupted: " + taskId);
        } catch (ExecutionException e) {
            LOGGER.warn("background task wait failed, taskId={}, error={}", taskId, e.getMessage());
        } catch (java.util.concurrent.CancellationException e) {
            return ToolCallResult.failed("Task cancelled: " + taskId);
        }
        terminal = terminalTasks.get(taskId);
        return terminal != null ? terminal.toResult() : ToolCallResult.pending(taskId, "Background task is finishing");
    }

    public ToolCallResult cancelTask(String taskId) {
        boolean running = runningTasks.containsKey(taskId);
        if (cancel(taskId)) return ToolCallResult.completed("Task cancelled: " + taskId);
        // still listed but no longer cancellable: it is settling, and its stored row is about to be closed
        if (running || terminalTasks.containsKey(taskId)) return ToolCallResult.failed("Task already finished: " + taskId);
        return persistence.cancelStored(sessionId, taskId)
                .orElseGet(() -> ToolCallResult.failed("Task not found or not running: " + taskId));
    }

    public void markConsumed(String taskId) {
        consumedTasks.mark(taskId);
    }

    /** Consumption is generation-scoped: a new run of the same id still owes its own notification. */
    public void markConsumed(TaskRef ref) {
        consumedTasks.mark(ref.taskId(), ref.generation());
    }

    public boolean isConsumed(String taskId) {
        return consumedTasks.isConsumed(taskId);
    }

    /**
     * The manager instance is already the session's authorization boundary: every context holding it
     * is entitled to the tasks it launched, so no second owner check is applied here. (Its session id
     * may differ from the agent context's, e.g. a test harness or a rebuilt session.)
     */
    public Optional<TaskCompletionRegistry.Entry> findCompletion(String taskId) {
        return completions.find(taskId);
    }

    /** Consumed or wait-suppressed notifications are dropped when the session drains its queue. */
    private boolean isNotificationSuperseded(String taskId, Long generation) {
        return consumedTasks.isConsumed(taskId, generation)
                || completions.isNotificationSuppressed(taskId, generation);
    }

    /** Reading a finished task's output file is an implicit consumption: the result already reached the model. */
    public void markOutputRead(String path) {
        if (path == null || path.isBlank()) return;
        terminalTasks.forEach((taskId, task) -> {
            if (task.outputRef() != null && TaskNotificationText.samePath(task.outputRef(), path)) consumedTasks.mark(taskId);
        });
    }

    private void recordTerminal(String taskId, String status, String result, String error, String outputRef,
                                TaskCompletionRegistry.Entry completion) {
        var terminalResult = TaskNotificationText.terminalResult(result, outputRef);
        // the durable row lands before any reader can see the settled task: a pod that only has the store
        // (a restarted one, or a sibling) would otherwise find the row still open and answer SERVER_TASK_LOST
        persistence.recordTerminal(new BackgroundTaskStore.StoredTask(
                taskId, sessionId, status, terminalResult, error, outputRef, true));
        var terminal = new TerminalTask(status, terminalResult, error, outputRef);
        terminalTasks.put(taskId, terminal);
        trimTerminalTasks();
        completion.complete(terminal.toResult().withStats("taskStatus", status));
    }

    private void trimTerminalTasks() {
        while (terminalTasks.size() > MAX_TERMINAL_TASKS) {
            terminalTasks.entrySet().stream()
                    .min(Comparator.comparingLong(entry -> entry.getValue().completedAtMs()))
                    // Notification suppression and consumption are generation tombstones and deliberately
                    // outlive the terminal result, so an already-queued notification cannot resurrect.
                    .ifPresent(entry -> terminalTasks.remove(entry.getKey()));
        }
    }

    private boolean cancelRunning(String taskId, RunningTask running) {
        if (!running.notified.compareAndSet(false, true)) return false;
        // The claim comes first: once this cancel holds it, the runnable returns without doing any work.
        boolean neverStarts = running.claimStart();
        running.cancelFuture();
        if (neverStarts) runNeverStarted(taskId, running);
        recordTerminal(taskId, "cancelled", null, "cancelled by user", running.outputRef, running.completion);
        endRunning(taskId, running);
        publishTerminal(taskId, "cancelled", running.outputRef, null, "cancelled by user", running);
        return true;
    }

    /**
     * A task cancelled before its runnable began never executes, so the caller's cleanup would never
     * run; hand it the release instead of leaving the armed state behind.
     */
    private void runNeverStarted(String taskId, RunningTask running) {
        if (running.onNeverStarted == null) return;
        try {
            running.onNeverStarted.run();
        } catch (RuntimeException e) {
            LOGGER.warn("background task never-started callback failed, taskId={}, error={}", taskId, e.getMessage());
        }
    }

    private void notifyTerminal(String taskId, String status, String result, String error, RunningTask running) {
        if (!running.notified.compareAndSet(false, true)) return;
        // the terminal record lands before the running entry disappears, so a poll/await arriving at the
        // completion boundary reads the settled result instead of "task not found"
        recordTerminal(taskId, status, result, error, running.outputRef, running.completion);
        endRunning(taskId, running);
        publishTerminal(taskId, status, running.outputRef, result, error, running);
    }

    /** Drops the in-flight entry once its terminal record exists: who reads the entry first, then the record, finds one. */
    private void endRunning(String taskId, RunningTask running) {
        runningTasks.remove(taskId, running);
        activeTaskCount.decrementAndGet();
    }

    private void publishTerminal(String taskId, String status, String outputRef, String result, String error,
                                 RunningTask running) {
        var generation = running.completion.ref().generation();
        boolean continuationExpected = running.notify && !running.completion.isNotificationSuppressed();
        if (taskRuns != null) {
            taskRuns.taskSettled(taskId, generation, outcomeOfStatus(status), continuationExpected, status);
        }
        if (continuationExpected) {
            deliverNotification(taskId, generation,
                    TaskNotificationText.buildNotificationXml(taskId, status, outputRef, result, error, generation));
        }
        dispatcher.accept(TaskStatusEvent.of(sessionId, taskId, status));
    }

    private void deliverNotification(String taskId, long generation, String xml) {
        if (taskRuns == null) {
            commandQueue.enqueueTaskNotification(xml);
            return;
        }
        // the record must precede the enqueue: the driver can drain and run the notification turn on
        // its own thread the moment the message is queued
        taskRuns.notificationQueued(taskId, generation, true);
        if (!commandQueue.enqueueTaskNotification(xml)) {
            taskRuns.notificationQueued(taskId, generation, false);
        }
    }

    public void cancelAll() {
        LOGGER.debug("cancelling all tasks, count={}", tasks.size());
        tasks.forEach(Task::cancel);
    }

    public void cancelAllRunning() {
        LOGGER.debug("cancelling all running tasks, count={}", runningTasks.size());
        for (var taskId : List.copyOf(runningTasks.keySet())) {
            var running = runningTasks.get(taskId);
            if (running != null) cancelRunning(taskId, running);
        }
    }

    public BackgroundTaskManager createChild() {
        return new BackgroundTaskManager(commandQueue, sinkFactory, sessionId, dispatcher, executor,
                new SharedTaskState(terminalTasks, consumedTasks, completions, taskRuns, activeTaskCount, persistence));
    }

    public List<Task> getTasks() {
        return Collections.unmodifiableList(tasks);
    }

    public record TaskHandle(String outputRef, Future<?> future) {
    }

    private static final class RunningTask {
        /** Null until the executor has returned it; the task can already run or be cancelled by then. */
        volatile Future<?> future;
        volatile boolean cancelled;
        final AtomicBoolean notified = new AtomicBoolean(false);
        final AtomicBoolean startClaimed = new AtomicBoolean(false);
        final String outputRef;
        final Runnable onNeverStarted;
        final boolean notify;
        final TaskCompletionRegistry.Entry completion;

        private RunningTask(String outputRef, Runnable onNeverStarted, boolean notify, TaskCompletionRegistry.Entry completion) {
            this.outputRef = outputRef;
            this.onNeverStarted = onNeverStarted;
            this.notify = notify;
            this.completion = completion;
        }

        /** Won by exactly one side: the runnable, which then does the work, or the cancel, which then knows it never will. */
        boolean claimStart() {
            return startClaimed.compareAndSet(false, true);
        }

        /**
         * Pairs with {@link #cancelFuture}: each side writes its own field before it reads the other's, so
         * at least one of them sees both and a cancel that came before the future is still carried out.
         */
        void attachFuture(Future<?> submitted) {
            future = submitted;
            if (cancelled) submitted.cancel(true);
        }

        void cancelFuture() {
            cancelled = true;
            var submitted = future;
            if (submitted != null) submitted.cancel(true);
        }
    }
}
