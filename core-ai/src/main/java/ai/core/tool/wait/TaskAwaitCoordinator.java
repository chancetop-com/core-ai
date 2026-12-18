package ai.core.tool.wait;

import ai.core.agent.CancelReason;
import ai.core.agent.CancellationException;
import ai.core.agent.ExecutionContext;
import ai.core.api.server.session.AgentWaitEvent;
import ai.core.llm.domain.FunctionCall;
import ai.core.tool.ToolCallAsyncTaskManager;
import ai.core.tool.ToolCallResult;
import ai.core.tool.async.AsyncToolTaskExecutor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Turns a {@link WaitRequest} into a parked turn: resolve the task source, subscribe to its
 * completion, and block the calling thread until the terminal snapshot arrives or the caller's
 * deadline/cancellation wins. The result is a normal tool result for the original call id — no
 * intermediate PENDING and no new user turn. A message the user sends while the turn is parked ends
 * the park as well: a steered message is injected only before the next model call, so a wait on a
 * task that runs for minutes would otherwise hold it back for the whole runtime of that task.
 *
 * @author stephen
 */
public final class TaskAwaitCoordinator {
    public static final long DEFAULT_MAX_MANAGED_WAIT_MS = 600_000L;
    public static final long DEFAULT_MAX_SANDBOX_WAIT_MS = 300_000L;
    private static final Logger LOGGER = LoggerFactory.getLogger(TaskAwaitCoordinator.class);
    private static final String SOURCE_BACKGROUND = "background";
    private static final String SOURCE_EXECUTOR = "executor";
    private static final String SOURCE_MANAGED = "managed";
    private static final long USER_INPUT_POLL_MILLIS = 100;

    private static volatile long maxManagedWaitMs = DEFAULT_MAX_MANAGED_WAIT_MS;
    private static volatile long maxSandboxWaitMs = DEFAULT_MAX_SANDBOX_WAIT_MS;

    private static final TaskAwaitCoordinator INSTANCE = new TaskAwaitCoordinator();

    public static TaskAwaitCoordinator getInstance() {
        return INSTANCE;
    }

    public static void configure(long maxManagedMs, long maxSandboxMs) {
        if (maxManagedMs > 0) maxManagedWaitMs = maxManagedMs;
        if (maxSandboxMs > 0) maxSandboxWaitMs = maxSandboxMs;
    }

    public static long maxManagedWaitMs() {
        return maxManagedWaitMs;
    }

    public static long maxSandboxWaitMs() {
        return maxSandboxWaitMs;
    }

    private static ToolCallResult resultWithin(CompletableFuture<ToolCallResult> future, long slice)
            throws InterruptedException, ExecutionException {
        try {
            return future.get(slice, TimeUnit.NANOSECONDS);
        } catch (TimeoutException e) {
            return null;
        }
    }

    private TaskAwaitCoordinator() {
    }

    public ToolCallResult await(WaitRequest request, FunctionCall functionCall, ExecutionContext context) {
        var scope = WaitExecutionScope.of(context, functionCall != null ? functionCall.id : null);
        var startedAt = System.currentTimeMillis();
        if (request.timeoutMs() < 0) {
            return failure("timeout_ms must be >= 0", null, startedAt, "invalid_timeout");
        }
        if (context.getWaitCapability() != WaitCapability.ENABLED) {
            return failure("WAIT_UNSUPPORTED: this host does not allow an agent to park on an async task; "
                    + "use action='poll' and continue", null, startedAt, "unsupported");
        }
        if (request.taskId().equals(context.getTaskId())) {
            return failure("WAIT_UNAVAILABLE: an execution cannot wait on the task that owns it", null,
                    startedAt, "unavailable");
        }

        var resolved = resolve(request.taskId(), scope, context);
        if (resolved.isEmpty()) {
            return failure("WAIT_UNAVAILABLE: task is not available to this session: " + request.taskId(),
                    null, startedAt, "unavailable");
        }
        var target = resolved.get();
        if (target.unsupportedReason() != null) {
            return failure(target.unsupportedReason(), null, startedAt, "unsupported");
        }

        var entry = target.entry();
        var waiter = entry.subscribe();
        var budget = effectiveTimeout(request.timeoutMs(), context, target.source(), target.sandboxTask());
        if (budget.immediateFailure() != null) {
            waiter.close();
            releaseSuppression(entry, target.source());
            return failure(budget.immediateFailure(), entry.ref(), startedAt, "timeout");
        }
        if (SOURCE_MANAGED.equals(target.source()) && !entry.isDone() && target.managed() != null) {
            target.managed().startWaitPolling(entry.ref().taskId(), entry);
        }

        try {
            emit(context, AgentWaitEvent.WAITING, entry.ref(), scope, budget.timeoutMs(), startedAt);
            return awaitTerminal(context, waiter, target, scope, budget, startedAt);
        } finally {
            emit(context, AgentWaitEvent.CLEARED, entry.ref(), scope, budget.timeoutMs(), startedAt);
        }
    }

    @SuppressWarnings("PMD.UseTryWithResources")
    private ToolCallResult awaitTerminal(ExecutionContext context, TaskCompletionRegistry.Waiter waiter,
                                         Resolution target, WaitExecutionScope scope, Budget budget, long startedAt) {
        var entry = target.entry();
        var cancelReason = new AtomicReference<String>();
        var token = scope.cancellationToken();
        Runnable unbind = token == null ? () -> {
        } : token.onCancel(() -> {
            cancelReason.set("WAIT_CANCELLED: the turn was cancelled while waiting for task " + entry.ref().taskId());
            waiter.cancel(cancelReason.get());
        });
        try {
            if (token != null) token.throwIfCancelled();
            var parked = park(context, waiter, target, budget);
            if (parked.steered()) return steered(target, waiter, startedAt);
            var terminal = parked.terminal();
            if (cancelReason.get() != null) {
                return failure(cancelReason.get(), entry.ref(), startedAt, "cancelled");
            }
            markManagedDelivered(target);
            emit(context, AgentWaitEvent.RESUMING, entry.ref(), scope, budget.timeoutMs(), startedAt);
            return completed(terminal, entry.ref(), startedAt);
        } catch (TimeoutException e) {
            // The completion may have landed between the deadline check and this catch; deliver it
            // rather than reporting a timeout for a task that is already finished.
            var raced = entry.peek();
            if (raced != null) {
                markManagedDelivered(target);
                emit(context, AgentWaitEvent.RESUMING, entry.ref(), scope, budget.timeoutMs(), startedAt);
                return completed(raced, entry.ref(), startedAt);
            }
            return timeoutResult(target, waiter, scope, budget, startedAt);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            waiter.cancel("WAIT_CANCELLED: interrupted while waiting for task " + entry.ref().taskId());
            return failure("WAIT_CANCELLED: interrupted while waiting for task " + entry.ref().taskId(),
                    entry.ref(), startedAt, "cancelled");
        } catch (CancellationException e) {
            var reason = cancelReason.get() != null ? cancelReason.get()
                    : "WAIT_CANCELLED: the turn was cancelled while waiting for task " + entry.ref().taskId();
            return failure(reason, entry.ref(), startedAt, "cancelled");
        } catch (ExecutionException e) {
            var cause = e.getCause();
            LOGGER.warn("async wait failed, taskId={}", entry.ref().taskId(), cause);
            return failure("WAIT_CANCELLED: wait failed: " + (cause != null ? cause.getMessage() : e.getMessage()),
                    entry.ref(), startedAt, "cancelled");
        } finally {
            unbind.run();
            waiter.close();
        }
    }

    private Parked park(ExecutionContext context, TaskCompletionRegistry.Waiter waiter, Resolution target,
                        Budget budget)
            throws InterruptedException, ExecutionException, TimeoutException {
        var bounded = budget.timeoutMs() > 0;
        var deadline = bounded ? System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(budget.timeoutMs()) : 0L;
        var poll = TimeUnit.MILLISECONDS.toNanos(USER_INPUT_POLL_MILLIS);
        while (true) {
            if (waiter.future().isDone()) return new Parked(waiter.future().get(), false);
            if (context.hasWaitingUserInput()) return leavePark(target);
            var slice = poll;
            if (bounded) {
                var remaining = deadline - System.nanoTime();
                if (remaining <= 0) throw new TimeoutException("wait deadline expired");
                slice = Math.min(poll, remaining);
            }
            var settled = resultWithin(waiter.future(), slice);
            if (settled != null) return new Parked(settled, false);
        }
    }

    private Parked leavePark(Resolution target) {
        var entry = target.entry();
        // A task that published its terminal while the park was ending must not lose that result
        // to the suppression this wait installed, so release first and look again.
        releaseSuppression(entry, target.source());
        var raced = entry.peek();
        return raced != null ? new Parked(raced, false) : new Parked(null, true);
    }

    private ToolCallResult steered(Resolution target, TaskCompletionRegistry.Waiter waiter, long startedAt) {
        var entry = target.entry();
        var message = "WAIT_INTERRUPTED: the user sent a new message while this turn was waiting for task "
                + entry.ref().taskId() + ". The task itself was not cancelled and keeps running; its completion "
                + "will arrive as an automatic notification. Read the latest user message and continue from it; "
                + "do NOT wait on this task again in this turn.";
        waiter.cancel(message);
        LOGGER.info("async wait interrupted by a new user message, taskId={}", entry.ref().taskId());
        return failure(message, entry.ref(), startedAt, "steered").withStats("errorCode", "WAIT_INTERRUPTED");
    }

    private ToolCallResult timeoutResult(Resolution target, TaskCompletionRegistry.Waiter waiter,
                                         WaitExecutionScope scope, Budget budget, long startedAt) {
        var entry = target.entry();
        waiter.cancel("WAIT_TIMEOUT: task " + entry.ref().taskId() + " is still running after " + budget.timeoutMs() + "ms");
        releaseSuppression(entry, target.source());
        // The run's hard time budget (not the caller's own bound) expired: end the turn now instead of
        // letting the loop attempt a model call the budget will reject anyway.
        if (budget.budgetLimited() && scope.cancellationToken() != null) {
            scope.cancellationToken().cancel(CancelReason.TIMEOUT);
        }
        LOGGER.debug("async wait timed out, taskId={}, timeoutMs={}, budgetLimited={}",
                entry.ref().taskId(), budget.timeoutMs(), budget.budgetLimited());
        var msg = new StringBuilder(256);
        msg.append("WAIT_TIMEOUT: task ").append(entry.ref().taskId())
                .append(" is still running after ").append(budget.timeoutMs())
                .append("ms (the task itself was not cancelled).");
        if (target.sandboxTask() && target.managed() != null) {
            target.managed().loadTaskData(entry.ref().taskId()).ifPresent(data -> {
                if (data.deadlineAtMs != null) {
                    long remaining = Math.max(0L, data.deadlineAtMs - System.currentTimeMillis());
                    msg.append(" remaining_budget_ms=").append(remaining).append('.');
                }
                if (data.progressJson != null && !data.progressJson.isBlank()) {
                    msg.append(" progress=").append(data.progressJson).append('.');
                }
            });
            msg.append(" Finish this turn to receive an automatic notification when it completes; do NOT use bash sleep to poll.");
        }
        return failure(msg.toString(), entry.ref(), startedAt, "timeout")
                .withStats("waitBudgetLimited", budget.budgetLimited())
                .withStats("errorCode", "WAIT_TIMEOUT");
    }

    private Optional<Resolution> resolve(String taskId, WaitExecutionScope scope, ExecutionContext context) {
        var taskManager = context.getTaskManager();
        if (taskManager != null && taskManager.hasTask(taskId)) {
            var entry = taskManager.findCompletion(taskId);
            if (entry.isEmpty()) {
                return Optional.of(new Resolution(null, null, "WAIT_UNAVAILABLE: task state is no longer retained: " + taskId, null, false));
            }
            if (!entry.get().isDone()) {
                entry.get().suppressAutoNotification();
            }
            return Optional.of(new Resolution(SOURCE_BACKGROUND, entry.get(), null, null, false));
        }
        var executor = AsyncToolTaskExecutor.getInstance();
        if (executor.getTaskInfo(taskId).isPresent()) {
            var entry = executor.findCompletion(taskId, scope.ownerScope());
            if (entry.isEmpty()) {
                return Optional.of(new Resolution(null, null, "WAIT_UNAVAILABLE: task state is no longer retained: " + taskId, null, false));
            }
            return Optional.of(new Resolution(SOURCE_EXECUTOR, entry.get(), null, null, false));
        }
        var managed = context.getAsyncTaskManager();
        if (managed != null && managed.hasTaskData(taskId)) {
            var entry = managed.findOrEnsureCompletion(taskId, scope.ownerScope());
            if (entry.isEmpty()) {
                return Optional.empty();
            }
            if (!entry.get().isDone()) {
                entry.get().suppressAutoNotification();
            }
            return Optional.of(new Resolution(SOURCE_MANAGED, entry.get(), null, managed, managed.isSandboxTask(taskId)));
        }
        return Optional.empty();
    }

    private Budget effectiveTimeout(long requestedTimeoutMs, ExecutionContext context, String source, boolean sandboxTask) {
        var timeout = requestedTimeoutMs;
        var budgetLimited = false;
        if (SOURCE_MANAGED.equals(source)) {
            long cap = sandboxTask ? maxSandboxWaitMs : maxManagedWaitMs;
            if (timeout <= 0 || timeout > cap) {
                timeout = cap;
            }
        }
        var budget = context.getRunBudget();
        if (budget != null && budget.time() != null) {
            long available = budget.time().remainingMillis() - budget.time().reserveMillis();
            if (available <= 0) {
                return new Budget(0, true, "WAIT_TIMEOUT: the run time budget is exhausted");
            }
            if (timeout <= 0 || timeout > available) {
                timeout = available;
                budgetLimited = true;
            }
        }
        return new Budget(timeout, budgetLimited, null);
    }

    private void markManagedDelivered(Resolution target) {
        if (SOURCE_MANAGED.equals(target.source()) && target.managed() != null) {
            target.managed().markNotificationDelivered(target.entry().ref().taskId());
        }
    }

    private ToolCallResult completed(ToolCallResult terminal, TaskRef ref, long startedAt) {
        var copy = terminal.snapshotCopy();
        copy.withStats("taskId", ref.taskId())
                .withStats("taskBackend", ref.backend())
                .withStats("taskGeneration", ref.generation())
                .withStats("waitedMs", System.currentTimeMillis() - startedAt);
        if (copy.isCompleted()) {
            return copy.withStats("waitOutcome", "completed");
        }
        if (copy.isFailed()) {
            var cancelled = "cancelled".equals(copy.getStats().get("taskStatus"));
            return copy.withStats("waitOutcome", cancelled ? "cancelled" : "failed");
        }
        return failure("WAIT_UNAVAILABLE: task " + ref.taskId() + " produced no terminal result",
                ref, startedAt, "unavailable");
    }

    private ToolCallResult failure(String message, TaskRef ref, long startedAt, String outcome) {
        var result = ToolCallResult.failed(message)
                .withStats("waitOutcome", outcome)
                .withStats("waitedMs", System.currentTimeMillis() - startedAt);
        if (ref != null) {
            result.withStats("taskId", ref.taskId())
                    .withStats("taskBackend", ref.backend())
                    .withStats("taskGeneration", ref.generation());
        }
        return result;
    }

    private void releaseSuppression(TaskCompletionRegistry.Entry entry, String source) {
        if ((SOURCE_BACKGROUND.equals(source) || SOURCE_MANAGED.equals(source)) && !entry.isDone()) {
            entry.releaseAutoNotification();
        }
    }

    private void emit(ExecutionContext context, String phase, TaskRef ref, WaitExecutionScope scope,
                      long timeoutMs, long startedAt) {
        if (context == null) return;
        var listener = context.getWaitEventListener();
        if (listener == null) return;
        var event = AgentWaitEvent.of(scope.ownerScope(), phase, ref.taskId());
        event.toolCallId = scope.toolCallId();
        event.backend = ref.backend();
        event.generation = ref.generation();
        event.deadlineMs = timeoutMs > 0 ? startedAt + timeoutMs : null;
        event.waitedMs = System.currentTimeMillis() - startedAt;
        try {
            listener.onWait(event);
        } catch (RuntimeException e) {
            LOGGER.debug("wait event listener failed, taskId={}", ref.taskId(), e);
        }
    }

    private record Resolution(String source, TaskCompletionRegistry.Entry entry, String unsupportedReason,
                              ToolCallAsyncTaskManager managed, boolean sandboxTask) {
    }

    private record Budget(long timeoutMs, boolean budgetLimited, String immediateFailure) {
    }

    private record Parked(ToolCallResult terminal, boolean steered) {
    }
}
