package ai.core.server.asynctask;

import ai.core.session.BackgroundTaskManager;
import ai.core.session.BackgroundTaskStore;
import ai.core.session.SessionCommandQueue;
import ai.core.tool.subagent.SubagentOutputSink;
import core.framework.db.Database;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class ServerBackgroundTaskPersistenceTest {
    @Test
    void openTaskFromPreviousPodTurnsLostOnPollWithoutDuplicateNotification() {
        var store = new InMemoryBackgroundTaskStore();
        store.saveRunning("bg-orphan-1", "sess-1", "/workspace/.core-ai/tasks/bg-orphan-1.out");

        // simulate server restart: fresh BackgroundTaskManager has empty in-memory maps
        var queue = new SessionCommandQueue();
        var restarted = new BackgroundTaskManager(queue, InMemorySink::new, "sess-1", event -> {
        }, null, store);

        assertTrue(restarted.hasTask("bg-orphan-1"));
        var polled = restarted.pollTask("bg-orphan-1");
        assertTrue(polled.isFailed());
        assertTrue(polled.getResult().contains("SERVER_TASK_LOST"));
        assertEquals("lost", store.find("sess-1", "bg-orphan-1").orElseThrow().status());
        assertTrue(store.find("sess-1", "bg-orphan-1").orElseThrow().notified());
        assertTrue(queue.drainSameMode().isEmpty(), "marking lost on restart must not emit duplicate notifications");
    }

    @Test
    void completedTaskRemainsQueryableAfterRestart() {
        var store = new InMemoryBackgroundTaskStore();
        var queue = new SessionCommandQueue();
        var original = new BackgroundTaskManager(queue, InMemorySink::new, "sess-2", event -> {
        }, null, store);

        original.submit("bg-done-1", () -> "subagent-answer", null);
        assertTrue(original.awaitTask("bg-done-1", 5000).isCompleted());

        var restarted = new BackgroundTaskManager(new SessionCommandQueue(), InMemorySink::new, "sess-2", event -> {
        }, null, store);
        var polled = restarted.pollTask("bg-done-1");
        assertTrue(polled.isCompleted());
        assertTrue(polled.getResult().contains("subagent-answer"));
    }

    @Test
    void taskNeverReadsAsMissingWhileItSettles() throws Exception {
        // no store: a reader can only answer from the manager's own running/terminal maps
        var manager = new BackgroundTaskManager(new SessionCommandQueue(), InMemorySink::new, "sess-3", event -> {
        });
        var release = new CountDownLatch(1);
        manager.submit("bg-settle-1", () -> {
            try {
                release.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return "subagent-answer";
        }, null);

        // a reader spinning across the completion boundary must never be told the task does not exist
        var missing = new AtomicBoolean(false);
        var reading = new AtomicBoolean(true);
        var reader = new Thread(() -> {
            while (reading.get()) {
                if (manager.pollTask("bg-settle-1").isFailed()) missing.set(true);
            }
        });
        reader.start();
        try {
            release.countDown();
            assertTrue(manager.awaitTask("bg-settle-1", 5000).isCompleted());
            assertTrue(manager.pollTask("bg-settle-1").isCompleted());
        } finally {
            // only flip the flag here: joining inside the finally block would let the checked
            // InterruptedException escape it and mask the failure being reported
            reading.set(false);
        }
        reader.join(5000);
        assertFalse(missing.get(), "a submitted task must stay visible while its terminal state lands");
    }

    @Test
    void aFinishedTaskIsOnlyReadableAsCompletedOnceItsRowIsDurable() throws Exception {
        var store = new GatedTerminalStore();
        var manager = new BackgroundTaskManager(new SessionCommandQueue(), InMemorySink::new, "sess-4", event -> {
        }, null, store);

        manager.submit("bg-durable-1", () -> "subagent-answer", null);
        assertTrue(store.terminalWriteStarted.await(5, TimeUnit.SECONDS), "the terminal row must be written when the run ends");

        // the run is over but its row is still open: answering "completed" from memory here would leave a
        // reader that only has the store (a restarted pod) marking the still-open row as SERVER_TASK_LOST
        assertTrue(manager.pollTask("bg-durable-1").isPending());

        store.releaseTerminalWrite.countDown();
        assertTrue(manager.awaitTask("bg-durable-1", 5000).isCompleted());

        var restarted = new BackgroundTaskManager(new SessionCommandQueue(), InMemorySink::new, "sess-4", event -> {
        }, null, store);
        var polled = restarted.pollTask("bg-durable-1");
        assertTrue(polled.isCompleted());
        assertTrue(polled.getResult().contains("subagent-answer"));
    }

    @Test
    void pgStoreUsesParameterizedSqlWithoutSingleQuotes() {
        var db = mock(Database.class);
        var store = new PgServerBackgroundTaskStore();
        store.database = db;

        store.saveRunning("t1", "s1", "/workspace/.core-ai/tasks/t1.out");
        store.markPodOpenTasksLost();
        store.purgeTerminalOlderThan(Duration.ofHours(24));

        var sqlCaptor = ArgumentCaptor.forClass(String.class);
        verify(db, atLeastOnce()).execute(sqlCaptor.capture(), any(Object[].class));
        for (var sql : sqlCaptor.getAllValues()) {
            assertFalse(sql.contains("'"), "core-ng forbids single quotes in SQL: " + sql);
        }
    }

    private static final class InMemoryBackgroundTaskStore implements BackgroundTaskStore {
        private final Map<String, StoredTask> rows = new ConcurrentHashMap<>();

        @Override
        public void saveRunning(String taskId, String sessionId, String outputRef) {
            rows.put(taskId, new StoredTask(taskId, sessionId, "running", null, null, outputRef, false));
        }

        @Override
        public void saveTerminal(StoredTask task) {
            rows.put(task.taskId(), task);
        }

        @Override
        public void markNotified(String taskId) {
            rows.computeIfPresent(taskId, (id, existing) -> new StoredTask(existing.taskId(), existing.sessionId(),
                    existing.status(), existing.result(), existing.error(), existing.outputRef(), true));
        }

        @Override
        public Optional<StoredTask> find(String sessionId, String taskId) {
            var task = rows.get(taskId);
            return task != null && sessionId.equals(task.sessionId()) ? Optional.of(task) : Optional.empty();
        }
    }

    /** Holds the terminal row back so a test can look at the task while its durable state is still open. */
    private static final class GatedTerminalStore implements BackgroundTaskStore {
        private final InMemoryBackgroundTaskStore delegate = new InMemoryBackgroundTaskStore();
        private final CountDownLatch terminalWriteStarted = new CountDownLatch(1);
        private final CountDownLatch releaseTerminalWrite = new CountDownLatch(1);

        @Override
        public void saveRunning(String taskId, String sessionId, String outputRef) {
            delegate.saveRunning(taskId, sessionId, outputRef);
        }

        @Override
        public void saveTerminal(StoredTask task) {
            terminalWriteStarted.countDown();
            try {
                releaseTerminalWrite.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            delegate.saveTerminal(task);
        }

        @Override
        public void markNotified(String taskId) {
            delegate.markNotified(taskId);
        }

        @Override
        public Optional<StoredTask> find(String sessionId, String taskId) {
            return delegate.find(sessionId, taskId);
        }
    }

    private record InMemorySink(String taskId) implements SubagentOutputSink {
        @Override
        public void write(String content) {
        }

        @Override
        public String getReference() {
            return "/workspace/.core-ai/tasks/" + taskId + ".out";
        }

        @Override
        public void close() {
        }
    }
}
