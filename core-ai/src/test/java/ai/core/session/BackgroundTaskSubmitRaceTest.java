package ai.core.session;

import ai.core.api.server.session.TaskStatusEvent;
import ai.core.session.lifecycle.TaskRunCoordinator;
import ai.core.session.lifecycle.TaskRunOutcome;
import ai.core.tool.subagent.SubagentOutputSink;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.AbstractExecutorService;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Cancels a task while submit() is still inside executor.submit: the task is already registered, but its future is
 * not known yet. The executor of each test runs the cancel at exactly that point, so nothing depends on timing.
 */
@Timeout(30)
class BackgroundTaskSubmitRaceTest {
    private final SessionCommandQueue queue = new SessionCommandQueue();
    private final List<String> statuses = new CopyOnWriteArrayList<>();
    private final AtomicInteger neverStarted = new AtomicInteger();
    private BackgroundTaskManager manager;

    @Test
    void cancelledBeforeItsRunnableBeganNeverStarts() {
        var ran = new AtomicBoolean();
        manager = manager(work -> {
            manager.cancelAllRunning();
            work.run();
        });

        var handle = manager.submit("t1", () -> {
            ran.set(true);
            return "done";
        }, null, neverStarted::incrementAndGet);

        assertFalse(ran.get(), "a task cancelled before it began must not run afterwards");
        assertEquals(1, neverStarted.get());
        assertTrue(handle.future().isDone());
        assertCancelledOnce("t1");
    }

    @Test
    void cancelledWhileRunningIsInterruptedOnceTheFutureIsKnown() throws Exception {
        var started = new CountDownLatch(1);
        var interrupted = new CountDownLatch(1);
        manager = manager(work -> {
            Thread.ofVirtual().start(work);
            awaitUninterrupted(started);
            assertTrue(manager.cancel("t1"));
        });

        var handle = manager.submit("t1", () -> {
            started.countDown();
            try {
                new CountDownLatch(1).await();
            } catch (InterruptedException e) {
                interrupted.countDown();
            }
            return "done";
        }, null, neverStarted::incrementAndGet);

        assertTrue(interrupted.await(5, TimeUnit.SECONDS), "the running work must still be interrupted");
        assertTrue(handle.future().isCancelled());
        assertEquals(0, neverStarted.get(), "work that began releases its own state");
        assertCancelledOnce("t1");
    }

    @Test
    void readersCopeWithATaskThatHasNoFutureYet() {
        manager = manager(work -> {
            assertTrue(manager.pollTask("t1").isPending());
            assertTrue(manager.awaitTask("t1", 1000).isPending());
            manager.cancelAllRunning();
            assertEquals("cancelled by user", manager.awaitTask("t1", 1000).getResult());
            work.run();
        });

        manager.submit("t1", () -> "done", null);

        assertEquals("cancelled by user", manager.pollTask("t1").getResult());
        assertCancelledOnce("t1");
    }

    @Test
    void aCancelNeverOvertakesTheLaunchRecord() throws Exception {
        var taskRuns = openRun();
        var store = new RecordingStore();
        manager = new BackgroundTaskManager(queue, InMemorySink::new, "test-session", event -> { }, taskRuns, store);
        store.onSaveRunning = manager::cancelAllRunning;

        var handle = manager.submit("t1", () -> "done", null, null, false);
        awaitDone(handle.future());
        taskRuns.executionEnded("turn-1", TaskRunCoordinator.ExecutionKind.ROOT, TaskRunOutcome.RETURNED, null);

        assertEquals(TaskRunOutcome.RETURNED, taskRuns.snapshot().outcome(), "the run must not wait for a task that has ended");
        assertEquals(2, store.saved.size(), store.saved.toString());
        assertEquals("running", store.saved.getFirst(), "a stored task must not end up as running");
        assertFalse(manager.hasRunningTasks());
    }

    @Test
    void rejectedTaskIsNotLeftBehindAsRunning() {
        manager = manager(work -> {
            throw new RejectedExecutionException("executor stopped");
        });

        assertThrows(RejectedExecutionException.class, () -> manager.submit("t1", () -> "done", null));

        assertFalse(manager.isRunning("t1"));
        manager.cancelAllRunning();
        assertTrue(statuses.isEmpty(), "a task that was never accepted has nothing to cancel");
        assertEquals(0, manager.runningTaskCount());
    }

    @Test
    void cancelThenRejectionSettlesTheTaskOnce() {
        manager = manager(work -> {
            manager.cancelAllRunning();
            throw new RejectedExecutionException("executor stopped");
        });

        assertThrows(RejectedExecutionException.class, () -> manager.submit("t1", () -> "done", null));

        assertCancelledOnce("t1");
    }

    private void assertCancelledOnce(String taskId) {
        assertEquals(List.of("cancelled"), statuses);
        assertFalse(manager.isRunning(taskId));
        assertEquals(0, manager.runningTaskCount());
        var batch = queue.drainSameMode();
        assertEquals(1, batch.values().size());
        assertTrue(batch.values().getFirst().value().contains("<status>cancelled</status>"), batch.values().getFirst().value());
    }

    private BackgroundTaskManager manager(Consumer<Runnable> insideSubmit) {
        return new BackgroundTaskManager(queue, InMemorySink::new, "test-session",
                event -> statuses.add(((TaskStatusEvent) event).status), new HookedExecutor(insideSubmit));
    }

    private TaskRunCoordinator openRun() {
        var taskRuns = new TaskRunCoordinator("test-session", "inc-1");
        taskRuns.openRoot("request-1");
        taskRuns.executionStarted("turn-1", TaskRunCoordinator.ExecutionKind.ROOT, List.of());
        return taskRuns;
    }

    private void awaitDone(Future<?> future) throws Exception {
        try {
            future.get(5, TimeUnit.SECONDS);
        } catch (CancellationException e) {
            assertTrue(future.isCancelled());
        }
    }

    private void awaitUninterrupted(CountDownLatch latch) {
        try {
            assertTrue(latch.await(5, TimeUnit.SECONDS));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** submit() returns the future only after the hook has returned. */
    private static final class HookedExecutor extends AbstractExecutorService {
        private final Consumer<Runnable> insideSubmit;

        private HookedExecutor(Consumer<Runnable> insideSubmit) {
            this.insideSubmit = insideSubmit;
        }

        @Override
        public void execute(Runnable work) {
            insideSubmit.accept(work);
        }

        @Override
        public void shutdown() {
        }

        @Override
        public List<Runnable> shutdownNow() {
            return List.of();
        }

        @Override
        public boolean isShutdown() {
            return false;
        }

        @Override
        public boolean isTerminated() {
            return false;
        }

        @Override
        public boolean awaitTermination(long timeout, TimeUnit unit) {
            return true;
        }
    }

    private static final class RecordingStore implements BackgroundTaskStore {
        private final List<String> saved = new CopyOnWriteArrayList<>();
        private Runnable onSaveRunning;

        @Override
        public void saveRunning(String taskId, String sessionId, String outputRef) {
            onSaveRunning.run();
            saved.add("running");
        }

        @Override
        public void saveTerminal(StoredTask task) {
            saved.add(task.status());
        }

        @Override
        public void markNotified(String taskId) {
        }

        @Override
        public Optional<StoredTask> find(String sessionId, String taskId) {
            return Optional.empty();
        }
    }

    private record InMemorySink(String taskId) implements SubagentOutputSink {
        @Override
        public void write(String content) {
        }

        @Override
        public String getReference() {
            return "memory://" + taskId;
        }

        @Override
        public void close() {
        }
    }
}
