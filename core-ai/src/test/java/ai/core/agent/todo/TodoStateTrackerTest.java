package ai.core.agent.todo;

import ai.core.agent.ExecutionContext;
import ai.core.agent.todo.TodoSnapshot.TodoSource;
import ai.core.llm.domain.Message;
import ai.core.llm.domain.RoleType;
import ai.core.tool.tools.TodoStore;
import ai.core.tool.tools.WriteTodoTaskTool;
import ai.core.tool.tools.WriteTodosTool;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * @author stephen
 */
class TodoStateTrackerTest {

    private static WriteTodosTool.Todo todo(String content, WriteTodosTool.Status status) {
        var item = new WriteTodosTool.Todo();
        item.content = content;
        item.status = status;
        return item;
    }

    @Test
    void tracksLiveWriteTodosAndSurvivesMessageCompression() {
        var context = ExecutionContext.builder().sessionId("s-1").build();
        var tool = new WriteTodosTool();
        var t1 = todo("Explore repo", WriteTodosTool.Status.COMPLETED);
        var t2 = todo("Fix array[0] bug", WriteTodosTool.Status.IN_PROGRESS);

        TodoStateTracker.of(context).beginRun();
        tool.writeTodos(List.of(t1, t2), context);

        var messages = new ArrayList<Message>();
        messages.add(Message.of(RoleType.USER, "[Previous Conversation Summary]\nSummary\n[End Summary]"));

        var snapshot = TodoStateTracker.of(context).resolve(context, messages);
        assertNotNull(snapshot);
        assertEquals(TodoSource.WRITE_TODOS, snapshot.source());
        assertTrue(snapshot.hasIncomplete());
        assertTrue(snapshot.updatedInCurrentRun());
        assertEquals(1, snapshot.completedCount());
        assertEquals(1, snapshot.incompleteCount());
        assertEquals("Fix array[0] bug", snapshot.incompleteItems().getFirst().content());
    }

    @Test
    void hydratesFromRestoredMessagesAndSkipsIgnoredMalformedToolResults() {
        var context = ExecutionContext.builder().sessionId("s-rebuild").build();
        var tool = new WriteTodosTool();
        var validResult = tool.writeTodos(List.of(
                todo("Step 1", WriteTodosTool.Status.COMPLETED),
                todo("Step [2] verify", WriteTodosTool.Status.PENDING)), null);

        var restored = List.of(
                Message.of(RoleType.USER, "Refactor service"),
                Message.of(RoleType.TOOL, validResult, WriteTodosTool.WT_TOOL_NAME, "call-1", null),
                Message.of(RoleType.TOOL,
                        "The todo update was ignored because its arguments were not valid JSON. Continue with the current task.",
                        WriteTodosTool.WT_TOOL_NAME, "call-2", null),
                Message.of(RoleType.ASSISTANT, "Should we keep backwards compatibility?"));

        TodoStateTracker.of(context).beginRun();
        var snapshot = TodoStateTracker.of(context).resolve(context, restored);

        assertNotNull(snapshot);
        assertTrue(snapshot.hasIncomplete());
        assertFalse(snapshot.updatedInCurrentRun());
        assertEquals("Step [2] verify", snapshot.incompleteItems().getFirst().content());
    }

    @Test
    void resolvesTaskV2StoreAndIgnoresInternalTasks() {
        var store = new SimpleMemoryTodoStore();
        var context = ExecutionContext.builder()
                .sessionId("s-v2")
                .todoStoreFactory(ignored -> store)
                .build();
        var taskTool = new WriteTodoTaskTool();

        TodoStateTracker.of(context).beginRun();
        var internalParams = new WriteTodoTaskTool.CreateTaskParams();
        internalParams.subject = "Internal bookkeeping";
        internalParams.description = "hidden";
        internalParams.metadata = Map.of("_internal", Boolean.TRUE);
        taskTool.createTask(internalParams, context);

        var realParams = new WriteTodoTaskTool.CreateTaskParams();
        realParams.subject = "Implement endpoint";
        realParams.description = "Add handler";
        var created = taskTool.createTask(realParams, context);

        var snapshot = TodoStateTracker.of(context).resolve(context, List.of());
        assertNotNull(snapshot);
        assertEquals(TodoSource.TASK_V2, snapshot.source());
        assertEquals(1, snapshot.items().size());
        assertTrue(snapshot.hasIncomplete());

        var update = new WriteTodoTaskTool.UpdateTaskParams();
        update.taskId = created.id;
        update.status = "completed";
        taskTool.updateTask(update, context);

        var afterComplete = TodoStateTracker.of(context).resolve(context, List.of());
        assertNotNull(afterComplete);
        assertFalse(afterComplete.hasIncomplete());
    }

    @Test
    void returnsNullWhenNoTodosExist() {
        var context = ExecutionContext.builder().sessionId("s-empty").build();
        TodoStateTracker.of(context).beginRun();
        assertNull(TodoStateTracker.of(context).resolve(context, List.of(Message.of(RoleType.USER, "hello"))));
    }

    private static final class SimpleMemoryTodoStore implements TodoStore {
        private final Map<String, WriteTodoTaskTool.TaskEntity> map = new ConcurrentHashMap<>();
        private int seq;

        @Override
        @SuppressFBWarnings("CFS_CONFUSING_FUNCTION_SEMANTICS")
        public WriteTodoTaskTool.TaskEntity create(WriteTodoTaskTool.TaskEntity task) {
            var id = String.valueOf(++seq);
            task.id = id;
            map.put(id, task);
            return task;
        }

        @Override
        public WriteTodoTaskTool.TaskEntity read(String taskId) {
            return map.get(taskId);
        }

        @Override
        public void write(String taskId, WriteTodoTaskTool.TaskEntity task) {
            map.put(taskId, task);
        }

        @Override
        public void delete(String taskId) {
            map.remove(taskId);
        }

        @Override
        public List<WriteTodoTaskTool.TaskEntity> listAll() {
            return new ArrayList<>(map.values());
        }

        @Override
        public void cleanup() {
            map.clear();
        }
    }
}
