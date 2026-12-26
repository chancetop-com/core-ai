package ai.core.session;

import ai.core.tool.wait.TaskCompletionRegistry;

import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * A background task that is still running: the handle its runnable and a cancelling caller share.
 *
 * @author stephen
 */
final class RunningTask {
    /** Null until the executor has returned it; the task can already run or be cancelled by then. */
    volatile Future<?> future;
    volatile boolean cancelled;
    final AtomicBoolean notified = new AtomicBoolean(false);
    final AtomicBoolean startClaimed = new AtomicBoolean(false);
    final String outputRef;
    final Runnable onNeverStarted;
    final boolean notify;
    final TaskCompletionRegistry.Entry completion;

    RunningTask(String outputRef, Runnable onNeverStarted, boolean notify, TaskCompletionRegistry.Entry completion) {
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
