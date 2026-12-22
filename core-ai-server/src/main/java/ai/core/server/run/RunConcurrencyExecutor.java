package ai.core.server.run;

import ai.core.server.runtime.RuntimeLimits;

import java.io.Serial;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * @author Lim Chen
 */
public final class RunConcurrencyExecutor {
    private static final int QUEUE_BACKSTOP = 500;
    private static final long REFRESH_MILLIS = 100;
    private final ExecutorService workers = Executors.newThreadPerTaskExecutor(Thread.ofVirtual().name("agent-run-", 0).factory());
    private final AdjustableSemaphore permits = new AdjustableSemaphore();
    private final AtomicInteger active = new AtomicInteger();
    private final AtomicInteger queued = new AtomicInteger();
    private final AtomicLong refreshAt = new AtomicLong(System.nanoTime());
    public final RunQueueAdmission admission = new RunQueueAdmission(this::queuedCount);

    public CompletableFuture<Void> submit(Runnable work) {
        return submit(work, new CompletableFuture<>());
    }

    CompletableFuture<Void> submit(Runnable work, CompletableFuture<Void> signal) {
        var limits = admission.limits();
        boolean reserved;
        synchronized (permits) {
            permits.resize(limits.maxConcurrentRunsPerPod);
            reserved = !permits.hasQueuedThreads() && permits.tryAcquire();
            if (!reserved) {
                int capacity = limits.runQueueCapacity <= 0 ? QUEUE_BACKSTOP : Math.min(limits.runQueueCapacity, QUEUE_BACKSTOP);
                if (queued.get() >= capacity) throw new RejectedExecutionException("Run queue full");
                queued.incrementAndGet();
            }
        }
        try {
            return CompletableFuture.runAsync(() -> execute(work, reserved, signal), workers);
        } catch (RejectedExecutionException e) {
            if (reserved) permits.release();
            else queued.decrementAndGet();
            throw e;
        }
    }

    public int activeCount() {
        return active.get();
    }

    public int queuedCount() {
        return queued.get();
    }

    public void shutdown(ScheduledExecutorService scheduler) {
        RunPools.awaitShutdown(workers, scheduler);
    }

    private void execute(Runnable work, boolean reserved, CompletableFuture<Void> signal) {
        if (!reserved && !awaitSlot(signal)) return;
        active.incrementAndGet();
        try {
            if (!signal.isDone()) work.run();
        } finally {
            active.decrementAndGet();
            permits.release();
        }
    }

    private boolean awaitSlot(CompletableFuture<Void> signal) {
        try {
            while (!permits.tryAcquire(REFRESH_MILLIS, TimeUnit.MILLISECONDS)) {
                if (signal.isDone()) return false;
                long now = System.nanoTime();
                long next = refreshAt.get();
                if (now - next >= 0 && refreshAt.compareAndSet(next, now + TimeUnit.MILLISECONDS.toNanos(REFRESH_MILLIS))) {
                    var limits = admission.limits();
                    synchronized (permits) {
                        permits.resize(limits.maxConcurrentRunsPerPod);
                    }
                }
            }
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new CompletionException(e);
        } finally {
            queued.decrementAndGet();
        }
    }

    private static final class AdjustableSemaphore extends Semaphore {
        @Serial
        private static final long serialVersionUID = 1L;
        private int capacity;

        AdjustableSemaphore() {
            super(0, true);
        }

        void resize(int limit) {
            int target = Math.clamp(limit, 1, RuntimeLimits.MAX_CONCURRENT_RUNS_PER_POD);
            if (target > capacity) release(target - capacity);
            if (target < capacity) reducePermits(capacity - target);
            capacity = target;
        }
    }
}
