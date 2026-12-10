package ai.core.agent.todo;

import ai.core.agent.todo.TodoSnapshot.TodoEntry;
import ai.core.agent.todo.TodoSnapshot.TodoSource;
import ai.core.decision.DecisionQuestion;
import ai.core.llm.domain.Message;
import ai.core.llm.domain.RoleType;
import ai.core.session.transcript.TranscriptProjection;
import ai.core.tool.tools.WriteTodoTaskTool;
import ai.core.tool.tools.WriteTodosTool;
import ai.core.utils.JsonUtil;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Builds the bounded System One decision state, the typed {@link DecisionQuestion}, and the differentiated
 * {@code <system-reminder>} messages for {@link TodoCompletionGuard}.
 *
 * @author stephen
 */
final class TodoCompletionPrompts {
    static final String QUESTION_NAME = "todo_turn_stop_reason";
    static final String LABEL_FORGOT = "FORGOT_TO_UPDATE_TODOS";
    static final String LABEL_PREMATURE = "STOPPED_PREMATURELY";
    static final String LABEL_WAITING = "WAITING_FOR_USER";
    static final String LABEL_BACKGROUND = "WAITING_FOR_BACKGROUND_WORK";
    static final String LABEL_DEFERRED = "DEFERRED_OR_SUPERSEDED";
    static final String STATE_FIELD_BACKGROUND_ACTIVE = "in_session_background_work_active";

    private static final int MAX_USER_CHARS = 2_000;
    private static final int MAX_OUTPUT_HEAD_CHARS = 3_000;
    private static final int MAX_OUTPUT_TAIL_CHARS = 5_000;
    private static final int MAX_OUTPUT_CHARS = MAX_OUTPUT_HEAD_CHARS + MAX_OUTPUT_TAIL_CHARS;
    private static final int MAX_TODO_ITEMS = 50;
    private static final int MAX_TODO_CONTENT_CHARS = 300;
    private static final int MAX_TOOL_NAMES = 20;
    private static final String TRUNCATED_MARKER = "\n...[middle truncated]...\n";

    static DecisionQuestion buildQuestion(TodoSource source) {
        var toolLabel = source == TodoSource.TASK_V2 ? WriteTodoTaskTool.TOOL_NAME_UPDATE : WriteTodosTool.WT_TOOL_NAME;
        var instructions = "The AI assistant just ended its turn (stopped calling tools) while its task/todo list still has "
                + "`in_progress` or `pending` items. Based on `user_message`, `todos`, `tools_called_in_current_turn`, "
                + "`assistant_last_output`, and `" + STATE_FIELD_BACKGROUND_ACTIVE
                + "`, classify why the assistant stopped while todos remain incomplete. Precedence rule: if any remaining "
                + "todo item could be started or progressed right now with the available tools, the assistant stopped "
                + "prematurely—that outranks waiting for an external job.";
        var criteria = new LinkedHashMap<String, String>();
        criteria.put(LABEL_FORGOT, "The assistant claims, summarizes, or implies in `assistant_last_output` that the "
                + "requested work is finished, without asking for user input, and simply forgot to call `" + toolLabel
                + "` to mark the remaining todo items as completed or remove obsolete items.");
        criteria.put(LABEL_PREMATURE, "The assistant has NOT finished the remaining todo items and is NOT waiting for "
                + "user input or approval—for example, it stopped mid-plan after an intermediate step, only stated what "
                + "it intends to do next in plain text without calling tools, or left planned steps undone without a blocker. "
                + "Also choose this when the assistant points at an external job that is still queued or running but the "
                + "remaining todo items include local work it could do in the meantime.");
        criteria.put(LABEL_WAITING, "The assistant intentionally paused to wait for the human user: asking a clarifying "
                + "question, presenting options or a plan/design for review, requesting confirmation/approval before a "
                + "sensitive or destructive action, or reporting an external blocker/missing credential/permission that requires user action.");
        criteria.put(LABEL_BACKGROUND, "The assistant stopped because it is waiting for work that runs outside this "
                + "session's tool loop—a detached process, a CI/build run, another agent, or a scheduled poll it started "
                + "earlier—and `assistant_last_output` explicitly names that job. Choose this ONLY if BOTH hold: (a) `"
                + STATE_FIELD_BACKGROUND_ACTIVE + "` is false, and (b) no remaining todo item can be started or progressed "
                + "right now with the available tools. If any remaining item is still actionable locally, choose "
                + LABEL_PREMATURE + " instead. Do NOT choose this label if the assistant claims the work is already finished.");
        criteria.put(LABEL_DEFERRED, "In `user_message`, the user asked to pause/cancel/skip the remaining tasks or "
                + "switched to an unrelated question, so leaving the old todo items unfinished in this turn is intentional.");
        return DecisionQuestion.choice(QUESTION_NAME, instructions, criteria);
    }

    static String buildStateJson(TodoSnapshot snapshot, List<Message> messages, String assistantLastOutput,
                                 boolean inSessionBackgroundWorkActive) {
        int lastUserIdx = findLastNonReminderUserIndex(messages);
        var userText = lastUserIdx >= 0 ? messages.get(lastUserIdx).getJoinedTextContent() : "";
        var state = new LinkedHashMap<String, Object>();
        state.put("user_message", truncateTail(userText, MAX_USER_CHARS));
        state.put("todos", buildTodosMap(snapshot));
        state.put("tools_called_in_current_turn", collectToolsInCurrentTurn(messages, lastUserIdx));
        state.put(STATE_FIELD_BACKGROUND_ACTIVE, inSessionBackgroundWorkActive);
        state.put("assistant_last_output", truncateHeadAndTail(assistantLastOutput));
        return JsonUtil.toJson(state);
    }

    static String buildReminderMessage(TodoSnapshot snapshot, String winningLabel) {
        var incompleteJson = JsonUtil.toJson(toIncompletePayload(snapshot.incompleteItems()));
        if (snapshot.source() == TodoSource.TASK_V2) {
            return LABEL_FORGOT.equals(winningLabel)
                    ? buildTaskV2ForgotReminder(incompleteJson)
                    : buildTaskV2PrematureReminder(incompleteJson);
        }
        return LABEL_FORGOT.equals(winningLabel)
                ? buildWriteTodosForgotReminder(incompleteJson)
                : buildWriteTodosPrematureReminder(incompleteJson);
    }

    private static String buildWriteTodosForgotReminder(String incompleteJson) {
        return "<system-reminder>\n"
                + "Your `write_todos` list still has unfinished items:\n"
                + incompleteJson + "\n\n"
                + "Your previous response has ALREADY been shown to the user.\n"
                + "- If the work for these items is genuinely completed (or any item is no longer needed), call `write_todos` now to mark completed items as `completed` (or remove obsolete items), then finish with one brief closing sentence WITHOUT repeating your previous full summary.\n"
                + "- If any item (such as verification or testing) was NOT actually completed yet, complete that work first and update `write_todos`.\n"
                + "- IMPORTANT: If you intentionally paused because you need user confirmation, approval, or input before proceeding, DO NOT execute unapproved actions — leave the remaining items as-is and briefly state what you need from the user.\n"
                + "</system-reminder>";
    }

    private static String buildWriteTodosPrematureReminder(String incompleteJson) {
        return "<system-reminder>\n"
                + "You stopped your turn while your `write_todos` list still has unfinished items, without requesting user input:\n"
                + incompleteJson + "\n\n"
                + "Please continue executing the remaining `in_progress` and `pending` tasks using the appropriate tools, and call `write_todos` to update each item's status as you complete and verify it.\n"
                + "IMPORTANT: If you actually stopped because an action requires user confirmation, approval, or missing information from the user, DO NOT execute unapproved actions — clearly state what decision or input you need from the user.\n"
                + "If you stopped because you are genuinely waiting for an external background job (CI run, detached process, another agent) to finish and there is nothing useful to do until then, say so in one sentence and leave these items as-is.\n"
                + "</system-reminder>";
    }

    private static String buildTaskV2ForgotReminder(String incompleteJson) {
        return "<system-reminder>\n"
                + "Your task list still has unfinished tasks:\n"
                + incompleteJson + "\n\n"
                + "Your previous response has ALREADY been shown to the user.\n"
                + "- If the work for these tasks is genuinely completed (or any task is no longer needed), call `task_update` now to mark completed tasks as `completed` (or `deleted` if obsolete), then finish with one brief closing sentence WITHOUT repeating your previous full summary.\n"
                + "- If any task (such as verification or testing) was NOT actually completed yet, complete that work first and update the task via `task_update`.\n"
                + "- IMPORTANT: If you intentionally paused because you need user confirmation, approval, or input before proceeding, DO NOT execute unapproved actions — leave the remaining tasks as-is and briefly state what you need from the user.\n"
                + "</system-reminder>";
    }

    private static String buildTaskV2PrematureReminder(String incompleteJson) {
        return "<system-reminder>\n"
                + "You stopped your turn while your task list still has unfinished tasks, without requesting user input:\n"
                + incompleteJson + "\n\n"
                + "Please continue executing the remaining `in_progress` and `pending` tasks using the appropriate tools, and call `task_update` to update each task's status as you complete and verify it.\n"
                + "IMPORTANT: If you actually stopped because an action requires user confirmation, approval, or missing information from the user, DO NOT execute unapproved actions — clearly state what decision or input you need from the user.\n"
                + "If you stopped because you are genuinely waiting for an external background job (CI run, detached process, another agent) to finish and there is nothing useful to do until then, say so in one sentence and leave these tasks as-is.\n"
                + "</system-reminder>";
    }

    private static Map<String, Object> buildTodosMap(TodoSnapshot snapshot) {
        var todos = new LinkedHashMap<String, Object>();
        todos.put("tool", snapshot.source() == TodoSource.TASK_V2
                ? WriteTodoTaskTool.TOOL_NAME_UPDATE : WriteTodosTool.WT_TOOL_NAME);
        todos.put("total", snapshot.items().size());
        todos.put("completed_count", snapshot.completedCount());
        todos.put("incomplete_count", snapshot.incompleteCount());
        todos.put("updated_in_current_turn", snapshot.updatedInCurrentRun());
        todos.put("items", selectBoundedItems(snapshot.items()));
        return todos;
    }

    private static List<Map<String, String>> selectBoundedItems(List<TodoEntry> items) {
        var selected = items.size() <= MAX_TODO_ITEMS ? items : prioritizeIncomplete(items);
        var rendered = new ArrayList<Map<String, String>>(selected.size());
        for (var entry : selected) {
            var row = new LinkedHashMap<String, String>();
            row.put("id", entry.id());
            row.put("status", entry.status());
            row.put("content", truncateTail(entry.content(), MAX_TODO_CONTENT_CHARS));
            rendered.add(row);
        }
        return rendered;
    }

    private static List<TodoEntry> prioritizeIncomplete(List<TodoEntry> items) {
        var chosen = new ArrayList<TodoEntry>(MAX_TODO_ITEMS);
        for (var item : items) {
            if (!item.completed() && chosen.size() < MAX_TODO_ITEMS) chosen.add(item);
        }
        for (var item : items) {
            if (item.completed() && chosen.size() < MAX_TODO_ITEMS) chosen.add(item);
        }
        return chosen;
    }

    private static List<Map<String, String>> toIncompletePayload(List<TodoEntry> incomplete) {
        var limit = Math.min(incomplete.size(), MAX_TODO_ITEMS);
        var list = new ArrayList<Map<String, String>>(limit);
        for (int i = 0; i < limit; i++) {
            var item = incomplete.get(i);
            var row = new LinkedHashMap<String, String>();
            row.put("id", item.id());
            row.put("status", item.status());
            row.put("content", truncateTail(item.content(), MAX_TODO_CONTENT_CHARS));
            list.add(row);
        }
        return list;
    }

    private static int findLastNonReminderUserIndex(List<Message> messages) {
        if (messages == null) return -1;
        for (int i = messages.size() - 1; i >= 0; i--) {
            var msg = messages.get(i);
            if (msg.role == RoleType.USER && !TranscriptProjection.isSystemReminder(msg.getJoinedTextContent())) {
                return i;
            }
        }
        return -1;
    }

    private static List<String> collectToolsInCurrentTurn(List<Message> messages, int fromIndex) {
        if (messages == null || messages.isEmpty()) return List.of();
        int start = Math.max(0, fromIndex);
        var names = new LinkedHashSet<String>();
        for (int i = start; i < messages.size() && names.size() < MAX_TOOL_NAMES; i++) {
            addAssistantToolNames(messages.get(i), names);
        }
        return List.copyOf(names);
    }

    private static void addAssistantToolNames(Message msg, Set<String> names) {
        if (msg.role != RoleType.ASSISTANT || msg.toolCalls == null) return;
        for (var call : msg.toolCalls) {
            if (call != null && call.function != null && call.function.name != null && names.size() < MAX_TOOL_NAMES) {
                names.add(call.function.name);
            }
        }
    }

    static String truncateHeadAndTail(String text) {
        if (text == null) return "";
        if (text.length() <= MAX_OUTPUT_CHARS) return text;
        return text.substring(0, MAX_OUTPUT_HEAD_CHARS)
                + TRUNCATED_MARKER
                + text.substring(text.length() - MAX_OUTPUT_TAIL_CHARS);
    }

    private static String truncateTail(String text, int maxChars) {
        if (text == null) return "";
        if (text.length() <= maxChars) return text;
        return text.substring(0, maxChars) + "...";
    }

    private TodoCompletionPrompts() {
    }
}
