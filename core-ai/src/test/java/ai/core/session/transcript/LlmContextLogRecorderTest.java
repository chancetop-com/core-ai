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
import ai.core.session.context.ContextProjectionOptions;
import ai.core.session.context.SessionContextProjector;
import ai.core.session.context.SessionContextView;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

/**
 * @author xander
 */
class LlmContextLogRecorderTest {
    private static Agent newAgent() {
        return Agent.builder().name("cli-test").llmProvider(mock(LLMProvider.class)).build();
    }

    @TempDir
    Path dir;

    @Test
    void doesNotCreateLogFileForAbandonedEmptySession() {
        var agent = newAgent();
        try (var recorder = new LlmContextLogRecorder(dir, "s-empty", agent, null)) {
            recorder.onTurnComplete(TurnCompleteEvent.cancelled("s-empty", ""));
        }
        assertFalse(LlmContextLogStore.exists(dir, "s-empty"));
    }

    @Test
    void recordsTurnsCompressionAndRewindAndRestoresWithoutDataCache() {
        var sessionId = "s-cli";
        var agent = newAgent();
        try (var recorder = new LlmContextLogRecorder(dir, sessionId, agent, null)) {
            recorder.onStatusChange(StatusChangeEvent.of(sessionId, SessionStatus.RUNNING));
            agent.getMessages().add(Message.of(RoleType.SYSTEM, "sys"));
            agent.getMessages().add(Message.of(RoleType.USER, "first question"));
            agent.getMessages().add(Message.of(RoleType.ASSISTANT, "first answer"));
            recorder.onTurnComplete(TurnCompleteEvent.of(sessionId, "first answer"));

            recorder.onStatusChange(StatusChangeEvent.of(sessionId, SessionStatus.RUNNING));
            var u2 = Message.of(RoleType.USER, "second question");
            agent.getMessages().add(u2);
            var synCall = Message.of(RoleType.ASSISTANT, null, null, null,
                    List.of(FunctionCall.of("mc_1", "function", "memory_compress", "{}")), "");
            var synRes = Message.of(RoleType.TOOL, "summary of first", "memory_compress", "mc_1", null);
            recorder.onCompressed(new CompressionSnapshot(false, List.of(synCall, synRes), List.of(u2)));

            agent.getMessages().clear();
            agent.getMessages().add(Message.of(RoleType.SYSTEM, "sys"));
            agent.getMessages().add(synCall);
            agent.getMessages().add(synRes);
            agent.getMessages().add(u2);
            agent.getMessages().add(Message.of(RoleType.ASSISTANT, "second answer"));
            recorder.onTurnComplete(TurnCompleteEvent.of(sessionId, "second answer"));

            var snapshot = SessionSnapshotReader.readLlmLog(dir, sessionId);
            assertEquals(2, snapshot.turns().size());
            assertEquals(1, snapshot.views().size());
            var preCompact = SessionContextProjector.project(
                    snapshot.turns(), snapshot.messages(), snapshot.views(), snapshot::readBlob,
                    ContextProjectionOptions.forFork(snapshot.turns().getFirst().lastLlmSeq(), false));
            assertEquals(2, preCompact.size());
            assertEquals("first question", preCompact.get(0).getJoinedTextContent());

            recorder.rewindLastTurn();
        }

        var rebuilt = newAgent();
        var restored = LlmContextLogRecorder.restoreIntoAgent(dir, sessionId, rebuilt);
        assertTrue(restored.isPresent());
        assertEquals(2, rebuilt.getMessages().size());
        assertEquals("first question", rebuilt.getMessages().get(0).getJoinedTextContent());
        assertEquals("first answer", rebuilt.getMessages().get(1).getJoinedTextContent());
    }

    @Test
    void materializesLegacyBaselineFromInMemoryMessagesBeforeFirstNewTurn() {
        var sessionId = "s-legacy-cli";
        var agent = newAgent();
        agent.restoreHistory(List.of(
                Message.of(RoleType.USER, "old q"),
                Message.of(RoleType.ASSISTANT, "old a")
        ));
        try (var recorder = new LlmContextLogRecorder(dir, sessionId, agent, null)) {
            recorder.onStatusChange(StatusChangeEvent.of(sessionId, SessionStatus.RUNNING));
            agent.getMessages().add(Message.of(RoleType.USER, "new q"));
            agent.getMessages().add(Message.of(RoleType.ASSISTANT, "new a"));
            recorder.onTurnComplete(TurnCompleteEvent.of(sessionId, "new a"));
        }

        var snapshot = SessionSnapshotReader.readLlmLog(dir, sessionId);
        assertEquals(2, snapshot.turns().size());
        assertTrue(snapshot.turns().get(0).legacyBaseline());
        assertFalse(snapshot.turns().get(1).legacyBaseline());

        var rebuilt = newAgent();
        LlmContextLogRecorder.restoreIntoAgent(dir, sessionId, rebuilt);
        assertEquals(4, rebuilt.getMessages().size());
        assertEquals("old q", rebuilt.getMessages().get(0).getJoinedTextContent());
        assertEquals("new a", rebuilt.getMessages().get(3).getJoinedTextContent());
    }

    @Test
    void undoAfterCancelledTurnDoesNotRewindPriorCommittedTurn() {
        var sessionId = "s-undo-cancel";
        var agent = newAgent();
        try (var recorder = new LlmContextLogRecorder(dir, sessionId, agent, null)) {
            recorder.onStatusChange(StatusChangeEvent.of(sessionId, SessionStatus.RUNNING));
            agent.getMessages().add(Message.of(RoleType.USER, "q1"));
            agent.getMessages().add(Message.of(RoleType.ASSISTANT, "a1"));
            recorder.onTurnComplete(TurnCompleteEvent.of(sessionId, "a1"));

            recorder.onStatusChange(StatusChangeEvent.of(sessionId, SessionStatus.RUNNING));
            var cancelledUser = Message.of(RoleType.USER, "q2-cancelled");
            agent.getMessages().add(cancelledUser);
            recorder.onTurnComplete(TurnCompleteEvent.cancelled(sessionId, ""));

            agent.getMessages().remove(cancelledUser);
            assertFalse(recorder.rewindRemovedMessages(List.of(cancelledUser)));
        }

        var snapshot = SessionSnapshotReader.readLlmLog(dir, sessionId);
        assertEquals(1, snapshot.turns().size());
        assertTrue(snapshot.turns().getFirst().isEligibleForProjection());
    }

    @Test
    void multiTurnLegacyBaselineRewindsOneTurnAtATime() {
        var sessionId = "s-legacy-multi";
        var agent = newAgent();
        var u1 = Message.of(RoleType.USER, "legacy q1");
        var a1 = Message.of(RoleType.ASSISTANT, "legacy a1");
        var u2 = Message.of(RoleType.USER, "legacy q2");
        var a2 = Message.of(RoleType.ASSISTANT, "legacy a2");
        agent.restoreHistory(List.of(u1, a1, u2, a2));
        try (var recorder = new LlmContextLogRecorder(dir, sessionId, agent, null)) {
            recorder.onStatusChange(StatusChangeEvent.of(sessionId, SessionStatus.RUNNING));
            var u3 = Message.of(RoleType.USER, "new q3");
            var a3 = Message.of(RoleType.ASSISTANT, "new a3");
            agent.getMessages().add(u3);
            agent.getMessages().add(a3);
            recorder.onTurnComplete(TurnCompleteEvent.of(sessionId, "new a3"));

            assertTrue(recorder.rewindRemovedMessages(List.of(u3, a3)));
            assertEquals(4, agent.getMessages().size());
            var currentMessages = List.copyOf(agent.getMessages());
            assertTrue(recorder.rewindRemovedMessages(currentMessages.subList(2, 4)));
            assertEquals(2, agent.getMessages().size());
            assertEquals("legacy q1", agent.getMessages().get(0).getJoinedTextContent());
            assertEquals("legacy a1", agent.getMessages().get(1).getJoinedTextContent());
        }
    }

    @Test
    void reconcilePreservesNewerDataAndCatchesUpLlmLog() {
        var sessionId = "s-data-ahead";
        try (var store = LlmContextLogStore.open(dir, sessionId)) {
            var m1 = store.appendMessage("t1", Message.of(RoleType.USER, "q1"), false);
            var m2 = store.appendMessage("t1", Message.of(RoleType.ASSISTANT, "a1"), false);
            store.appendTurnCommit("t1", m1.seq(), m2.seq(), null, false);
        }

        var agent = newAgent();
        agent.restoreHistory(List.of(
                Message.of(RoleType.USER, "q1"),
                Message.of(RoleType.ASSISTANT, "a1"),
                Message.of(RoleType.USER, "q2-newer"),
                Message.of(RoleType.ASSISTANT, "a2-newer")
        ));
        try (var _ = LlmContextLogRecorder.attachToAgent(dir, sessionId, agent, null, true)) {
            assertEquals(4, agent.getMessages().size());
            assertEquals("a2-newer", agent.getMessages().get(3).getJoinedTextContent());
        }

        var snapshot = SessionSnapshotReader.readLlmLog(dir, sessionId);
        assertEquals(2, snapshot.turns().size());
        assertEquals(4, snapshot.messages().size());
    }

    @Test
    void idleManualCompactAfterFailedTurnExcludesFailedMessagesAndAnchorsOnEligibleTurn() {
        var sessionId = "s-compact-after-fail";
        var agent = newAgent();
        try (var recorder = new LlmContextLogRecorder(dir, sessionId, agent, null)) {
            recorder.onStatusChange(StatusChangeEvent.of(sessionId, SessionStatus.RUNNING));
            var u1 = Message.of(RoleType.USER, "q1");
            var a1 = Message.of(RoleType.ASSISTANT, "a1");
            agent.getMessages().add(u1);
            agent.getMessages().add(a1);
            recorder.onTurnComplete(TurnCompleteEvent.of(sessionId, "a1"));

            recorder.onStatusChange(StatusChangeEvent.of(sessionId, SessionStatus.RUNNING));
            var failedUser = Message.of(RoleType.USER, "failed-turn");
            agent.getMessages().add(failedUser);
            recorder.onError(ErrorEvent.of(sessionId, "boom", null));

            var summary = Message.of(RoleType.USER, "summary of q1");
            recorder.onCompressed(new CompressionSnapshot(true, List.of(summary), List.of(a1, failedUser)));
        }

        var snapshot = SessionSnapshotReader.readLlmLog(dir, sessionId);
        assertEquals(1, snapshot.turns().size());
        assertEquals(1, snapshot.views().size());
        var view = snapshot.views().getFirst();
        assertEquals(SessionContextView.TYPE_MANUAL_COMPACT, view.viewType());
        assertEquals(snapshot.turns().getFirst().turnId(), view.afterTurnId());
        assertEquals(snapshot.turns().getFirst().lastLlmSeq(), view.afterLlmSeq());

        var projected = SessionContextProjector.project(
                snapshot.turns(), snapshot.messages(), snapshot.views(), snapshot::readBlob,
                ContextProjectionOptions.forResume());
        assertEquals(2, projected.size());
        assertEquals("summary of q1", projected.get(0).getJoinedTextContent());
        assertEquals("a1", projected.get(1).getJoinedTextContent());
    }
}
