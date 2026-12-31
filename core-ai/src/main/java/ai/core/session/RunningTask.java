package ai.core.session;

import ai.core.tool.wait.TaskCompletionRegistry;

import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * A background task in flight: its future, its launch claim and its settle-once guard.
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
    final boolean daemon;
    final Runnable onCancel;

    RunningTask(String outputRef, Runnable onNeverStarted, boolean notify, TaskCompletionRegistry.Entry completion) {
        this(outputRef, onNeverStarted, notify, completion, false, null);
    }

    RunningTask(String outputRef, Runnable onNeverStarted, boolean notify, TaskCompletionRegistry.Entry completion,
                boolean daemon, Runnable onCancel) {
        this.outputRef = outputRef;
        this.onNeverStarted = onNeverStarted;
        this.notify = notify;
        this.completion = completion;
        this.daemon = daemon;
        this.onCancel = onCancel;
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
        if (onCancel != null) {
            onCancel.run();
        }
        var submitted = future;
        if (submitted != null) submitted.cancel(true);
    }
}
