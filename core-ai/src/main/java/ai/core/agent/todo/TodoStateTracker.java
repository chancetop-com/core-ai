package ai.core.agent.todo;

import ai.core.agent.ExecutionContext;
import ai.core.agent.todo.TodoSnapshot.TodoEntry;
import ai.core.agent.todo.TodoSnapshot.TodoSource;
import ai.core.llm.domain.Message;
import ai.core.llm.domain.RoleType;
import ai.core.tool.approval.AgentHarnessSnapshot;
import ai.core.tool.tools.WriteTodoTaskTool;
import ai.core.tool.tools.WriteTodosTool;
import ai.core.utils.JsonUtil;
import com.fasterxml.jackson.core.type.TypeReference;

import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Per-session tracker for active todo state across {@link WriteTodosTool} (V1) and
 * {@link WriteTodoTaskTool} (V2), surviving context compression while lazily hydrating from restored
 * message history on session rebuild.
 *
 * @author stephen
 */
public final class TodoStateTracker {
    public static final String CONTEXT_KEY = ExecutionContext.INTERNAL_VARIABLE_PREFIX + "todoStateTracker";
    private static final String REMINDER_HEADER = "Here are the latest contents of your todo list:";
    private static final String REMINDER_FOOTER = "Continue on with the tasks at hand if applicable.";
    private static final Type TODO_LIST_TYPE = new TypeReference<List<WriteTodosTool.Todo>>() {
    }.getType();
    private static final Set<String> TASK_V2_TOOLS = Set.of(
            WriteTodoTaskTool.TOOL_NAME_CREATE,
            WriteTodoTaskTool.TOOL_NAME_UPDATE,
            WriteTodoTaskTool.TOOL_NAME_LIST,
            WriteTodoTaskTool.TOOL_NAME_GET);

    public static TodoStateTracker of(ExecutionContext context) {
        if (context == null) return null;
        var existing = context.getCustomVariables().get(CONTEXT_KEY);
        if (existing instanceof TodoStateTracker tracker) {
            return tracker;
        }
        var created = new TodoStateTracker();
        context.getCustomVariables().put(CONTEXT_KEY, created);
        return created;
    }

    public static void recordWriteTodos(ExecutionContext context, List<WriteTodosTool.Todo> todos) {
        var tracker = of(context);
        if (tracker != null) tracker.recordV1(todos);
    }

    public static void recordTaskV2Touch(ExecutionContext context) {
        var tracker = of(context);
        if (tracker != null) tracker.touchV2();
    }

    public static void markDirectReturn(ExecutionContext context) {
        var tracker = of(context);
        if (tracker != null) tracker.directReturnInCurrentRun = true;
    }

    private static List<TodoEntry> mapV1Entries(List<WriteTodosTool.Todo> todos) {
        if (todos == null || todos.isEmpty()) return List.of();
        var entries = new ArrayList<TodoEntry>(todos.size());
        int index = 1;
        for (var todo : todos) {
            if (todo != null) {
                var status = todo.status == null ? WriteTodosTool.Status.PENDING : todo.status;
                var content = todo.content == null ? "" : todo.content;
                entries.add(new TodoEntry(String.valueOf(index), content,
                        status.name().toLowerCase(Locale.ROOT), status == WriteTodosTool.Status.COMPLETED));
                index++;
            }
        }
        return List.copyOf(entries);
    }

    private static List<TodoEntry> mapV2Entries(List<WriteTodoTaskTool.TaskEntity> tasks) {
        if (tasks == null || tasks.isEmpty()) return List.of();
        var entries = new ArrayList<TodoEntry>(tasks.size());
        for (var task : tasks) {
            if (task != null && !isInternalTask(task)) {
                var rawStatus = task.status == null || task.status.isBlank()
                        ? "pending"
                        : task.status.trim().toLowerCase(Locale.ROOT);
                var subject = task.subject == null ? "" : task.subject;
                var id = task.id == null ? "" : task.id;
                entries.add(new TodoEntry(id, subject, rawStatus, "completed".equals(rawStatus)));
            }
        }
        return List.copyOf(entries);
    }

    private static boolean isInternalTask(WriteTodoTaskTool.TaskEntity task) {
        return task.metadata != null && Boolean.TRUE.equals(task.metadata.get("_internal"));
    }

    private static String extractTodosJson(String text) {
        if (text == null || text.isBlank()) return null;
        int headerIdx = text.indexOf(REMINDER_HEADER);
        int footerIdx = headerIdx >= 0 ? text.indexOf(REMINDER_FOOTER, headerIdx + REMINDER_HEADER.length()) : -1;
        var candidate = headerIdx >= 0 && footerIdx > headerIdx
                ? text.substring(headerIdx + REMINDER_HEADER.length(), footerIdx).trim()
                : text.trim();
        int start = candidate.indexOf('[');
        int end = candidate.lastIndexOf(']');
        if (start < 0 || end < start) return null;
        return candidate.substring(start, end + 1);
    }

    private static boolean hasTaskV2Enabled(ExecutionContext context, List<Message> messages) {
        var registry = context.getToolRegistry();
        if (registry != null && registry.getToolCalls().stream()
                .anyMatch(tool -> WriteTodoTaskTool.TOOL_NAME_CREATE.equals(tool.getName()))) {
            return true;
        }
        if (messages == null) return false;
        return messages.stream().anyMatch(msg -> msg.role == RoleType.TOOL
                && msg.name != null && TASK_V2_TOOLS.contains(msg.name));
    }

    private final Set<String> suppressedFingerprints = Collections.synchronizedSet(new HashSet<>());
    private final AtomicInteger currentRunSeq = new AtomicInteger();
    private volatile List<TodoEntry> v1Entries;
    private volatile String v1Fingerprint;
    private volatile int v1UpdatedRunSeq = -1;
    private volatile int v2UpdatedRunSeq = -1;
    private volatile boolean hydratedFromHistory;
    private volatile boolean directReturnInCurrentRun;

    public void beginRun() {
        currentRunSeq.incrementAndGet();
        directReturnInCurrentRun = false;
    }

    public boolean hadDirectReturnInCurrentRun() {
        return directReturnInCurrentRun;
    }

    public void recordV1(List<WriteTodosTool.Todo> todos) {
        var mapped = mapV1Entries(todos);
        this.v1Entries = mapped;
        this.v1Fingerprint = mapped.isEmpty() ? null : TodoSnapshot.computeFingerprint(TodoSource.WRITE_TODOS, mapped);
        this.v1UpdatedRunSeq = currentRunSeq.get();
        this.hydratedFromHistory = true;
    }

    public void touchV2() {
        this.v2UpdatedRunSeq = currentRunSeq.get();
    }

    public void suppress(String fingerprint) {
        if (fingerprint != null && !fingerprint.isBlank()) {
            suppressedFingerprints.add(fingerprint);
        }
    }

    public boolean isSuppressed(String fingerprint) {
        return fingerprint != null && suppressedFingerprints.contains(fingerprint);
    }

    public AgentHarnessSnapshot.TodoTrackerSnapshot captureSnapshot() {
        List<String> suppressed;
        synchronized (suppressedFingerprints) {
            suppressed = List.copyOf(suppressedFingerprints);
        }
        return new AgentHarnessSnapshot.TodoTrackerSnapshot(
                currentRunSeq.get(), v1Entries, v1Fingerprint, v1UpdatedRunSeq,
                v2UpdatedRunSeq, hydratedFromHistory, directReturnInCurrentRun, suppressed);
    }

    public void restoreFrom(AgentHarnessSnapshot.TodoTrackerSnapshot snapshot) {
        if (snapshot == null) return;
        currentRunSeq.set(snapshot.currentRunSeq());
        v1Entries = snapshot.v1Entries();
        v1Fingerprint = snapshot.v1Fingerprint();
        v1UpdatedRunSeq = snapshot.v1UpdatedRunSeq();
        v2UpdatedRunSeq = snapshot.v2UpdatedRunSeq();
        hydratedFromHistory = snapshot.hydratedFromHistory();
        directReturnInCurrentRun = snapshot.directReturnInCurrentRun();
        synchronized (suppressedFingerprints) {
            suppressedFingerprints.clear();
            if (snapshot.suppressedFingerprints() != null) {
                suppressedFingerprints.addAll(snapshot.suppressedFingerprints());
            }
        }
    }

    public TodoSnapshot resolve(ExecutionContext context, List<Message> messages) {
        if (v1Entries == null && !hydratedFromHistory) {
            hydrateFromMessages(messages);
        }
        var currentV1 = v1Entries;
        if (currentV1 != null && !currentV1.isEmpty()) {
            return new TodoSnapshot(TodoSource.WRITE_TODOS, currentV1, v1Fingerprint,
                    v1UpdatedRunSeq == currentRunSeq.get());
        }
        return resolveTaskV2(context, messages);
    }

    private void hydrateFromMessages(List<Message> messages) {
        hydratedFromHistory = true;
        if (messages == null || messages.isEmpty()) return;
        for (int i = messages.size() - 1; i >= 0; i--) {
            var msg = messages.get(i);
            if (msg.role == RoleType.TOOL && WriteTodosTool.WT_TOOL_NAME.equals(msg.name)) {
                var parsed = tryParseTodos(msg.getJoinedTextContent());
                if (parsed != null) {
                    var mapped = mapV1Entries(parsed);
                    this.v1Entries = mapped;
                    this.v1Fingerprint = mapped.isEmpty()
                            ? null
                            : TodoSnapshot.computeFingerprint(TodoSource.WRITE_TODOS, mapped);
                    return;
                }
            }
        }
    }

    private List<WriteTodosTool.Todo> tryParseTodos(String text) {
        var json = extractTodosJson(text);
        if (json == null) return null;
        try {
            return JsonUtil.fromJson(TODO_LIST_TYPE, json);
        } catch (RuntimeException e) {
            return null;
        }
    }

    private TodoSnapshot resolveTaskV2(ExecutionContext context, List<Message> messages) {
        if (context == null || context.getTodoStoreFactory() == null || context.getSessionId() == null) {
            return null;
        }
        if (v2UpdatedRunSeq < 0 && !hasTaskV2Enabled(context, messages)) {
            return null;
        }
        try {
            var store = context.getTodoStoreFactory().create(context.getSessionId());
            var entries = mapV2Entries(store.listAll());
            if (entries.isEmpty()) return null;
            var fingerprint = TodoSnapshot.computeFingerprint(TodoSource.TASK_V2, entries);
            return new TodoSnapshot(TodoSource.TASK_V2, entries, fingerprint, v2UpdatedRunSeq == currentRunSeq.get());
        } catch (RuntimeException e) {
            return null;
        }
    }
}
