package ai.core.cli.acp;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * @author xander
 */
class AcpPromptQueueTest {
    private final AtomicInteger stops = new AtomicInteger();
    private final AcpPromptQueue queue = new AcpPromptQueue(() -> { }, stops::incrementAndGet);

    @Test
    void runsOnAVirtualThreadAndReturnsTheResult() {
        assertTrue(queue.run(() -> Thread.currentThread().isVirtual(), Boolean.FALSE));
    }

    @Test
    void passesFailuresOn() {
        assertEquals("a", assertThrows(IllegalArgumentException.class, () -> queue.run(() -> {
            throw new IllegalArgumentException("a");
        }, "stopped")).getMessage());
        assertEquals("b", assertThrows(AssertionError.class, () -> queue.run(() -> {
            throw new AssertionError("b");
        }, "stopped")).getMessage());
        assertEquals("next", queue.run(() -> "next", "stopped"));
    }

    @Test
    @Timeout(20)
    void nextPromptWaitsForTheOneThatIsStillEnding() throws InterruptedException {
        var order = new CopyOnWriteArrayList<String>();
        var started = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var first = Thread.ofVirtual().start(() -> queue.run(() -> {
            order.add("first starts");
            started.countDown();
            await(release);
            return order.add("first ends");
        }, Boolean.FALSE));
        assertTrue(started.await(10, TimeUnit.SECONDS));
        var second = Thread.ofVirtual().start(() -> queue.run(() -> order.add("second"), Boolean.FALSE));
        while (second.getState() != Thread.State.WAITING) Thread.onSpinWait();
        release.countDown();
        first.join();
        second.join();

        assertEquals(List.of("first starts", "first ends", "second"), order);
    }

    @Test
    @Timeout(20)
    void interruptReachesThePromptAndTheResultStillArrives() throws InterruptedException {
        var started = new CountDownLatch(1);
        var result = new CopyOnWriteArrayList<String>();
        var caller = Thread.ofPlatform().start(() -> {
            result.add(queue.run(() -> {
                started.countDown();
                await(new CountDownLatch(1));
                return Thread.interrupted() ? "interrupted" : "timed out";
            }, "stopped"));
            result.add(Thread.interrupted() ? "kept" : "lost");
        });
        assertTrue(started.await(10, TimeUnit.SECONDS));
        caller.interrupt();
        caller.join();

        assertEquals(List.of("interrupted", "kept"), result);
    }

    @Test
    @Timeout(20)
    void firstStopNeverMeansAPromptThatWaits() throws InterruptedException {
        var results = new CopyOnWriteArrayList<String>();
        var started = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var first = Thread.ofVirtual().start(() -> results.add(queue.run(() -> {
            started.countDown();
            await(release);
            return "first ran";
        }, "first stopped")));
        assertTrue(started.await(10, TimeUnit.SECONDS));
        var second = Thread.ofVirtual().start(() -> results.add(queue.run(() -> "second ran", "second stopped")));
        while (second.getState() != Thread.State.WAITING) Thread.onSpinWait();
        queue.stop();
        release.countDown();
        first.join();
        second.join();
        assertEquals(List.of("first ran", "second ran"), results.stream().sorted().toList());
        assertEquals(1, stops.get());
    }

    @Test
    void stopThatIsHandledLateDoesNotMeanThePromptThatCameAfterIt() {
        var pressedAt = System.nanoTime();
        var stopsWhileRunning = queue.run(() -> {
            queue.stop(pressedAt);
            var late = stops.get();
            queue.stop();
            return List.of(late, stops.get());
        }, List.of());

        assertEquals(List.of(0, 1), stopsWhileRunning);
    }

    @Test
    @Timeout(20)
    void stopThatArrivesTogetherWithTheNextPromptDoesNotMeanIt() throws InterruptedException {
        var results = new CopyOnWriteArrayList<String>();
        var started = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var first = Thread.ofVirtual().start(() -> results.add(queue.run(() -> {
            started.countDown();
            await(release);
            return "first ran";
        }, "first stopped")));
        await(started);
        queue.stop();
        var second = Thread.ofVirtual().start(() -> results.add(queue.run(() -> "second ran", "second stopped")));
        while (second.getState() != Thread.State.WAITING) Thread.onSpinWait();
        queue.stop();
        release.countDown();
        first.join();
        second.join();

        assertEquals(List.of("first ran", "second ran"), results.stream().sorted().toList());
    }

    @Test
    @Timeout(20)
    void closedQueueStartsNoFurtherPrompt() throws InterruptedException {
        var results = new CopyOnWriteArrayList<String>();
        var started = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var first = Thread.ofVirtual().start(() -> results.add(queue.run(() -> {
            started.countDown();
            await(release);
            return "first ran";
        }, "first stopped")));
        await(started);
        var second = Thread.ofVirtual().start(() -> results.add(queue.run(() -> "second ran", "second stopped")));
        while (second.getState() != Thread.State.WAITING) Thread.onSpinWait();
        queue.close();
        release.countDown();
        first.join();
        second.join();

        assertEquals(List.of("first ran", "second stopped"), results.stream().sorted().toList());
        assertEquals("later stopped", queue.run(() -> "later ran", "later stopped"));
    }

    private void await(CountDownLatch latch) {
        try {
            assertTrue(latch.await(10, TimeUnit.SECONDS));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
