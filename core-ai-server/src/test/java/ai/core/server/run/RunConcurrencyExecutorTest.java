package ai.core.server.run;

import ai.core.server.runtime.RuntimeLimits;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * @author Lim Chen
 */
class RunConcurrencyExecutorTest {
    private static RuntimeLimits limits(int max) {
        var limits = new RuntimeLimits();
        limits.maxConcurrentRunsPerPod = max;
        limits.runQueueCapacity = 1;
        return limits;
    }

    private static void waitFor(CountDownLatch release) {
        try {
            assertTrue(release.await(5, TimeUnit.SECONDS));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError(e);
        }
    }

    private final RunConcurrencyExecutor pool = new RunConcurrencyExecutor();

    @AfterEach
    void close() {
        pool.shutdown(Executors.newSingleThreadScheduledExecutor());
    }

    @Test
    void twentyVirtualThreadsEnterWithoutQueueing() {
        var entered = new CountDownLatch(20);
        var release = new CountDownLatch(1);
        var results = new ArrayList<CompletableFuture<Void>>();
        try {
            for (int i = 0; i < 20; i++) {
                results.add(pool.submit(() -> {
                    assertTrue(Thread.currentThread().isVirtual());
                    assertTrue(Thread.currentThread().getName().startsWith("agent-run-"));
                    entered.countDown();
                    waitFor(release);
                }));
            }
            waitFor(entered);
            assertEquals(20, pool.activeCount());
            assertEquals(0, pool.queuedCount());
        } finally {
            release.countDown();
        }
        results.forEach(CompletableFuture::join);
        assertEquals(0, pool.activeCount());
    }

    @Test
    void resizingWakesQueuedWorkAndShrinkingDoesNotEvictRunningWork() {
        var current = new AtomicReference<>(limits(1));
        pool.admission.limitsSupplier = current::get;
        var first = new CountDownLatch(1);
        var second = new CountDownLatch(1);
        var began = new CountDownLatch(1);
        var resized = new CountDownLatch(1);
        try {
            var running = pool.submit(() -> {
                began.countDown();
                waitFor(first);
            });
            waitFor(began);
            var waiting = pool.submit(() -> {
                resized.countDown();
                waitFor(second);
            });
            assertEquals(1, pool.queuedCount());
            assertTrue(pool.admission.queueFull());
            assertThrows(RejectedExecutionException.class, () -> pool.submit(() -> { }));
            current.set(limits(2));
            waitFor(resized);
            assertEquals(2, pool.activeCount());
            current.set(limits(1));
            var last = pool.submit(() -> { });
            first.countDown();
            running.join();
            assertFalse(last.isDone());
            assertEquals(1, pool.activeCount());
            second.countDown();
            waiting.join();
            last.join();
            assertEquals(0, pool.queuedCount());
        } finally {
            first.countDown();
            second.countDown();
        }
    }
}
