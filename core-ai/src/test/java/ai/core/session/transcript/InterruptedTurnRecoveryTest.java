package ai.core.session.transcript;

import ai.core.agent.Agent;
import ai.core.api.server.session.ErrorEvent;
import ai.core.api.server.session.SessionStatus;
import ai.core.api.server.session.StatusChangeEvent;
import ai.core.api.server.session.TurnCompleteEvent;
import ai.core.context.CompressionSnapshot;
import ai.core.llm.LLMProvider;
import ai.core.llm.domain.FunctionCall;
import ai.core.llm.domain.Message;
import ai.core.llm.domain.RoleType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

/**
 * @author xander
 */
class InterruptedTurnRecoveryTest {
    private static final String ID = "s-cut";

    private static Agent newAgent() {
        return Agent.builder().name("cut-test").llmProvider(mock(LLMProvider.class)).build();
    }

    private static List<String> texts(Agent agent) {
        return agent.getMessages().stream().map(message -> String.valueOf(message.getJoinedTextContent())).toList();
    }

    private static void running(LlmContextLogRecorder recorder) {
        recorder.onStatusChange(StatusChangeEvent.of(ID, SessionStatus.RUNNING));
    }

    @TempDir
    Path dir;

    /** Adds a turn to the transcript; without an ending it is the turn a crash left open. */
    private void transcriptTurn(String question, Boolean cancelled) {
        try (var store = TranscriptStore.open(dir, ID)) {
            var start = new TranscriptRecord();
            start.seq = store.maxSeq() + 1;
            start.kind = TranscriptKinds.TURN_START;
            start.turnId = "t" + start.seq;
            start.put("inputs", List.of(Map.of("text", question)));
            store.append(start);
            if (cancelled == null) return;
            var end = new TranscriptRecord();
            end.seq = start.seq + 1;
            end.kind = TranscriptKinds.TURN_COMPLETE;
            end.turnId = start.turnId;
            end.put("cancelled", cancelled);
            store.append(end);
        }
    }

    private void completeTurn(LlmContextLogRecorder recorder, Agent agent, String question, String answer) {
        running(recorder);
        agent.getMessages().add(Message.of(RoleType.USER, question));
        agent.getMessages().add(Message.of(RoleType.ASSISTANT, answer));
        recorder.onTurnComplete(TurnCompleteEvent.of(ID, answer));
    }

    @Test
    void recoversTheCheckpointedStepsOfAKilledTurn() throws IOException {
        var agent = newAgent();
        var recorder = new LlmContextLogRecorder(dir, ID, agent, null);
        completeTurn(recorder, agent, "q1", "a1");
        running(recorder);
        agent.getMessages().add(Message.of(RoleType.USER, "q2"));
        recorder.checkpoint();
        agent.getMessages().add(Message.of(RoleType.ASSISTANT, "looking", null, null,
                List.of(FunctionCall.of("c1", "function", "read_file", "{}"))));
        agent.getMessages().add(Message.of(RoleType.TOOL, "content", "read_file", "c1", null));
        recorder.checkpoint();
        transcriptTurn("q2", null);
        // killed here: no terminal event and no close; the snapshot file still ends at the first turn
        Files.writeString(dir.resolve(ID + ".data"), "{}");

        var reloaded = newAgent();
        reloaded.restoreHistory(List.of(Message.of(RoleType.USER, "q1"), Message.of(RoleType.ASSISTANT, "a1")));
        assertTrue(InterruptedTurnRecovery.recover(dir, ID, reloaded));
        assertEquals(List.of("q1", "a1", "q2", "looking", "content"), texts(reloaded));
        assertEquals("q2", reloaded.getHistory().get(2).getTextContent());

        // the recovered turn is an ordinary committed one from now on
        assertFalse(InterruptedTurnRecovery.recover(dir, ID, reloaded));
        try (var _ = LlmContextLogRecorder.attachToAgent(dir, ID, reloaded, null, true)) {
            assertEquals(5, reloaded.getMessages().size());
        }
    }

    @Test
    void keepsTheCompressedWindowOfAKilledTurn() throws IOException {
        var agent = newAgent();
        var recorder = new LlmContextLogRecorder(dir, ID, agent, null);
        completeTurn(recorder, agent, "q1", "a1");
        running(recorder);
        var question = Message.of(RoleType.USER, "q2");
        agent.getMessages().add(question);
        var summary = Message.of(RoleType.USER, "summary of q1");
        recorder.onCompressed(new CompressionSnapshot(false, List.of(summary), List.of(question)));
        agent.getMessages().clear();
        agent.getMessages().addAll(List.of(summary, question, Message.of(RoleType.ASSISTANT, "step")));
        recorder.checkpoint();
        transcriptTurn("q2", null);
        Files.writeString(dir.resolve(ID + ".data"), "{}");

        var reloaded = newAgent();
        reloaded.restoreHistory(List.of(Message.of(RoleType.USER, "q1"), Message.of(RoleType.ASSISTANT, "a1")));
        assertTrue(InterruptedTurnRecovery.recover(dir, ID, reloaded));
        assertEquals(List.of("summary of q1", "q2", "step"), texts(reloaded));
        assertEquals("q2", reloaded.getHistory().get(2).getTextContent());
    }

    @Test
    void leavesOutATurnAnOlderVersionStoppedWithoutSayingSo() throws IOException {
        var agent = newAgent();
        var recorder = new LlmContextLogRecorder(dir, ID, agent, null);
        completeTurn(recorder, agent, "q1", "a1");
        running(recorder);
        agent.getMessages().add(Message.of(RoleType.USER, "stopped"));
        recorder.checkpoint();
        transcriptTurn("q1", Boolean.FALSE);
        transcriptTurn("stopped", Boolean.TRUE);
        Files.writeString(dir.resolve(ID + ".data"), "{}");

        var reloaded = newAgent();
        reloaded.restoreHistory(List.of(Message.of(RoleType.USER, "q1"), Message.of(RoleType.ASSISTANT, "a1")));
        assertFalse(InterruptedTurnRecovery.recover(dir, ID, reloaded));
        assertEquals(List.of("q1", "a1"), texts(reloaded));
        assertNull(SessionSnapshotReader.readLlmLogWithOpenTurn(dir, ID).openTurnId(), "settled once and for all");
    }

    @Test
    void doesNotTakeAnEditorsDeadTurnForItsOwn() throws IOException {
        var agent = newAgent();
        var recorder = new LlmContextLogRecorder(dir, ID, agent, null);
        completeTurn(recorder, agent, "q1", "a1");
        transcriptTurn("q1", Boolean.FALSE);
        transcriptTurn("q2, killed before its first model call", null);
        running(recorder);
        agent.getMessages().add(Message.of(RoleType.USER, "asked in the editor"));
        recorder.checkpoint();
        Files.writeString(dir.resolve(ID + ".data"), "{}");

        var reloaded = newAgent();
        reloaded.restoreHistory(List.of(Message.of(RoleType.USER, "q1"), Message.of(RoleType.ASSISTANT, "a1")));
        assertFalse(InterruptedTurnRecovery.recover(dir, ID, reloaded));
        assertEquals(List.of("q1", "a1"), texts(reloaded));
    }

    @Test
    void doesNotVouchForATurnTheLogNeverReceived() throws IOException {
        var agent = newAgent();
        var recorder = new LlmContextLogRecorder(dir, ID, agent, null);
        running(recorder);
        agent.getMessages().add(Message.of(RoleType.USER, "q2"));
        recorder.checkpoint();
        transcriptTurn("q1", Boolean.FALSE);
        transcriptTurn("q2", null);
        Files.writeString(dir.resolve(ID + ".data"), "{}");

        var reloaded = newAgent();
        reloaded.restoreHistory(List.of(Message.of(RoleType.USER, "q1"), Message.of(RoleType.ASSISTANT, "a1")));
        assertTrue(InterruptedTurnRecovery.recover(dir, ID, reloaded));
        assertEquals(List.of("q1", "a1", "q2"), texts(reloaded));
        assertNull(SessionSnapshotReader.readLlmLog(dir, ID).lastCommittedEventSeq());
    }

    @Test
    void commitsATurnTheRuntimeCutOffButNotOneTheUserStopped() {
        var agent = newAgent();
        try (var recorder = new LlmContextLogRecorder(dir, ID, agent, null)) {
            running(recorder);
            agent.getMessages().add(Message.of(RoleType.USER, "cut off"));
            recorder.checkpoint();
            var interrupted = TurnCompleteEvent.cancelled(ID, "");
            interrupted.interrupted = Boolean.TRUE;
            recorder.onTurnComplete(interrupted);

            running(recorder);
            agent.getMessages().add(Message.of(RoleType.USER, "stopped"));
            recorder.checkpoint();
            recorder.onTurnComplete(TurnCompleteEvent.cancelled(ID, ""));
        }
        var snapshot = SessionSnapshotReader.readLlmLogWithOpenTurn(dir, ID);
        assertEquals(1, snapshot.turns().size());
        assertEquals(1, snapshot.messages().size());
        assertTrue(snapshot.messages().getFirst().payloadJson().contains("cut off"));
        assertFalse(InterruptedTurnRecovery.recover(dir, ID, newAgent()), "a stopped turn must not come back as a crash");
    }

    @Test
    void failedTurnIsNotMistakenForAKilledOne() {
        var agent = newAgent();
        try (var recorder = new LlmContextLogRecorder(dir, ID, agent, null)) {
            running(recorder);
            agent.getMessages().add(Message.of(RoleType.USER, "boom"));
            recorder.checkpoint();
            recorder.onError(ErrorEvent.of(ID, "boom", null));
        }
        assertFalse(SessionSnapshotReader.hasReadableLlmLog(dir, ID));
    }
}
