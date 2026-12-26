package ai.core.cli.appserver;

import ai.core.llm.domain.FunctionCall;
import ai.core.llm.domain.Message;
import ai.core.llm.domain.RoleType;
import ai.core.session.transcript.TranscriptKinds;
import ai.core.session.transcript.TranscriptRecord;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * @author xander
 */
class ContinuationPromptTest {
    private static final InterruptedRun RUN = new InterruptedRun("r1", 0, 100, "turn-1", 0, false);

    private static Message called(String... ids) {
        return Message.of(RoleType.ASSISTANT, "", null, null,
                List.of(ids).stream().map(id -> FunctionCall.of(id, "function", "run", "{}")).toList());
    }

    private final List<TranscriptRecord> turn = new ArrayList<>();

    private TranscriptRecord add(String kind) {
        var record = new TranscriptRecord();
        record.kind = kind;
        record.ts = 1;
        turn.add(record);
        return record;
    }

    private void asked(String source, String text) {
        add(TranscriptKinds.TURN_START).put("source", source).put("inputs", List.of(Map.of("text", text)));
    }

    private void call(String id, String status) {
        add(TranscriptKinds.TOOL_START).put("callId", id).put("toolName", "run").put("arguments", "{\"id\":\"" + id + "\"}");
        if (status != null) add(TranscriptKinds.TOOL_RESULT).put("callId", id).put("status", status);
    }

    private String prompt(Message... context) {
        return ContinuationPrompt.of(RUN, turn, turn, List.of(context));
    }

    @Test
    void namesOnlyTheCallsOfTheStepThatWasCutOff() {
        asked("user", "q");
        call("seen", "success");
        call("done", "success");
        call("cut", null);
        var prompt = prompt(Message.of(RoleType.USER, "q"), called("seen"));
        assertFalse(prompt.contains("\"seen\""), prompt);
        assertTrue(prompt.contains("{\"id\":\"done\"} -> finished successfully"), prompt);
        assertTrue(prompt.contains("{\"id\":\"cut\"} -> outcome unknown"), prompt);
    }

    @Test
    void callsThatASummaryReplacedAreNotLost() {
        asked("user", "q");
        for (int i = 0; i < 16; i++) call("old-" + i, "success");
        add(TranscriptKinds.COMPRESSION).put("completed", Boolean.TRUE);
        call("cut", null);
        var prompt = prompt(Message.of(RoleType.USER, "q"), Message.of(RoleType.USER, "summary"));
        assertFalse(prompt.contains("old-"), prompt);
        assertTrue(prompt.contains("cut"), prompt);
    }

    @Test
    void aLongRequestTheModelStillSeesIsNotRepeated() {
        var request = "please ".repeat(60) + "do it";
        asked("user", request);
        assertFalse(prompt(Message.of(RoleType.USER, request)).contains("no longer shows"));
        assertTrue(prompt(Message.of(RoleType.USER, "something else")).contains(request));
    }

    @Test
    void reportsBackgroundTasksWhoseResultNeverReachedTheModel() {
        asked("user", "q");
        for (var id : List.of("task-stopped", "task-waiting", "task-told", "task-read")) {
            add(TranscriptKinds.TOOL_RESULT).put("callId", "c-" + id).put("taskId", id).put("status", "async_launched");
        }
        add(TranscriptKinds.TASK_STATUS).put("taskId", "task-stopped").put("status", "cancelled");
        for (var id : List.of("task-waiting", "task-told", "task-read")) {
            add(TranscriptKinds.TASK_STATUS).put("taskId", id).put("status", "completed");
        }
        add(TranscriptKinds.TOOL_RESULT).put("callId", "c-read").put("taskId", "task-read").put("status", "success");
        asked("task_note", "<task-id>task-told</task-id>");
        var prompt = prompt(Message.of(RoleType.USER, "q"));
        assertTrue(prompt.contains("- task-stopped: stopped"), prompt);
        assertTrue(prompt.contains("- task-waiting: finished, but its result was not delivered"), prompt);
        assertFalse(prompt.contains("- task-told"), prompt);
        assertFalse(prompt.contains("- task-read"), prompt);
    }
}
