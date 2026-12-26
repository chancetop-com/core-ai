package ai.core.session;

import ai.core.tool.subagent.SubagentOutputSink;
import ai.core.tool.wait.TaskCompletionRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.io.Serial;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.AbstractExecutorService;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Reads a task at the moment it finishes. The map of finished tasks lets a test act right after a reader has looked
 * into it, or right before a result lands in it, so nothing depends on timing.
 */
@Timeout(30)
class BackgroundTaskFinishBoundaryTest {
    private final Map<String, TerminalTask> terminalTasks = new HookedTerminalTasks();
    private final ManualExecutor executor = new ManualExecutor();
    private Runnable afterRead;
    private Runnable beforeWrite;

    @Test
    void pollFindsATaskThatFinishesMeanwhile() {
        var manager = manager(null);
        manager.submit("t1", () -> "done", null);
        afterRead = executor::runSubmitted;

        var result = manager.pollTask("t1");

        assertFalse(manager.isRunning("t1"), "the task has to finish during the poll");
        assertTrue(result.isPending(), result.getResult());
        assertEquals("done", manager.pollTask("t1").getResult());
    }

    @Test
    void awaitReturnsTheResultOfATaskThatFinishesMeanwhile() {
        var manager = manager(null);
        manager.submit("t1", () -> "done", null);
        afterRead = executor::runSubmitted;

        var result = manager.awaitTask("t1", 1000);

        assertTrue(result.isCompleted(), result.getResult());
        assertEquals("done", result.getResult());
    }

    @Test
    void cancelDoesNotMarkATaskThatIsSettlingAsLost() {
        var store = new RowStore();
        var manager = manager(store);
        var answers = new CopyOnWriteArrayList<String>();
        manager.submit("t1", () -> "done", null);
        beforeWrite = () -> answers.add(manager.cancelTask("t1").getResult());

        executor.runSubmitted();

        assertEquals(List.of("Task already finished: t1"), answers);
        assertEquals(List.of("running", "completed"), store.statuses);
        assertEquals("done", manager.pollTask("t1").getResult());
    }

    private BackgroundTaskManager manager(BackgroundTaskStore store) {
        var shared = new SharedTaskState(terminalTasks, new ConsumedTasks(), new TaskCompletionRegistry("background", null),
                null, new AtomicInteger(), new BackgroundTaskPersistence(store));
        return new BackgroundTaskManager(new SessionCommandQueue(), InMemorySink::new, "test-session", event -> { }, executor, shared);
    }

    private final class HookedTerminalTasks extends ConcurrentHashMap<String, TerminalTask> {
        @Serial
        private static final long serialVersionUID = 1L;

        @Override
        public TerminalTask get(Object taskId) {
            var found = super.get(taskId);
            var hook = afterRead;
            afterRead = null;
            if (hook != null) hook.run();
            return found;
        }

        @Override
        public TerminalTask put(String taskId, TerminalTask task) {
            var hook = beforeWrite;
            beforeWrite = null;
            if (hook != null) hook.run();
            return super.put(taskId, task);
        }
    }

    /** Keeps the submitted work until the test runs it on its own thread. */
    private static final class ManualExecutor extends AbstractExecutorService {
        private Runnable submitted;

        @Override
        public void execute(Runnable work) {
            submitted = work;
        }

        private void runSubmitted() {
            submitted.run();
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

    private static final class RowStore implements BackgroundTaskStore {
        private final List<String> statuses = new CopyOnWriteArrayList<>();
        private StoredTask row;

        @Override
        public void saveRunning(String taskId, String sessionId, String outputRef) {
            saveTerminal(new StoredTask(taskId, sessionId, "running", null, null, outputRef, false));
        }

        @Override
        public void saveTerminal(StoredTask task) {
            row = task;
            statuses.add(task.status());
        }

        @Override
        public void markNotified(String taskId) {
        }

        @Override
        public Optional<StoredTask> find(String sessionId, String taskId) {
            return Optional.ofNullable(row);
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
