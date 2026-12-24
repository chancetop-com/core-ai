package ai.core.server.session.context;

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
import ai.core.server.domain.ChatMessage;
import ai.core.server.session.ChatMessageService;
import ai.core.session.context.ContextProjectionOptions;
import ai.core.session.context.SessionContextProjector;
import ai.core.session.context.SessionContextTurn;
import ai.core.session.context.SessionContextView;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

/**
 * @author xander
 */
class SessionContextRecorderAndRestoreTest {
    private static Agent newAgent() {
        return Agent.builder().name("test-agent").llmProvider(mock(LLMProvider.class)).build();
    }

    private static ChatMessage chatMessage(String sessionId, long seq, String role, String content) {
        var msg = new ChatMessage();
        msg.id = UUID.randomUUID().toString();
        msg.sessionId = sessionId;
        msg.seq = seq;
        msg.role = role;
        msg.content = content;
        msg.createdAt = ZonedDateTime.now();
        return msg;
    }

    private InMemoryTurnStore turnStore;
    private InMemoryMessageStore messageStore;
    private InMemoryViewStore viewStore;
    private FakeChatMessageService chatMessageService;
    private SessionContextService contextService;

    @BeforeEach
    void setUp() {
        turnStore = new InMemoryTurnStore();
        messageStore = new InMemoryMessageStore();
        viewStore = new InMemoryViewStore();
        chatMessageService = new FakeChatMessageService();
        contextService = SessionContextService.forTest(turnStore, messageStore, viewStore, null, chatMessageService);
    }

    @Test
    void recordsAndRestoresToolCallsWithExtraContent() {
        var sessionId = "s-tools";
        var agent = newAgent();
        var recorder = newRecorder(sessionId, agent);

        chatMessageService.addHistoryAndPendingUser(sessionId, 1L, "check weather");
        recorder.onStatusChange(StatusChangeEvent.of(sessionId, SessionStatus.RUNNING));

        var call = FunctionCall.of("call_1", "function", "get_weather", "{\"city\":\"SF\"}");
        call.extraContent = Map.of("google", Map.of("thought_signature", "sig_xyz"));
        var assistantTool = Message.of(RoleType.ASSISTANT, null, null, null, List.of(call), "");
        var toolResult = Message.of(RoleType.TOOL, "72F sunny", "get_weather", "call_1", null);
        agent.getMessages().add(Message.of(RoleType.SYSTEM, "system prompt"));
        agent.getMessages().add(Message.of(RoleType.USER, "check weather"));
        agent.getMessages().add(assistantTool);
        agent.getMessages().add(toolResult);
        agent.getMessages().add(Message.of(RoleType.ASSISTANT, "It is 72F and sunny."));

        chatMessageService.finishTurn(sessionId, 2L, "It is 72F and sunny.");
        recorder.onTurnComplete(TurnCompleteEvent.of(sessionId, "It is 72F and sunny."));

        assertEquals(1, turnStore.listBySession(sessionId).size());
        assertEquals(4, messageStore.listBySession(sessionId).size());

        var rebuilt = newAgent();
        var restored = contextService.restoreHistory(rebuilt, sessionId).orElseThrow();
        assertEquals(4, restored.size());
        assertEquals(4, rebuilt.getMessages().size());
        assertEquals(RoleType.USER, rebuilt.getMessages().get(0).role);
        var restoredCall = rebuilt.getMessages().get(1).toolCalls.getFirst();
        assertEquals("call_1", restoredCall.id);
        assertNotNull(restoredCall.extraContent);
        assertEquals("72F sunny", rebuilt.getMessages().get(2).getJoinedTextContent());
        assertEquals("It is 72F and sunny.", rebuilt.getMessages().get(3).getJoinedTextContent());
    }

    @Test
    void capturesMidTurnCompressionAndSupportsPreCompactionProjection() {
        var sessionId = "s-compress";
        var agent = newAgent();
        var recorder = newRecorder(sessionId, agent);

        runSimpleTurn(sessionId, agent, recorder, 2L, "q1", "a1");
        var turn1 = turnStore.listBySession(sessionId).getFirst();

        chatMessageService.addHistoryAndPendingUser(sessionId, 3L, "q2");
        recorder.onStatusChange(StatusChangeEvent.of(sessionId, SessionStatus.RUNNING));
        var u2 = Message.of(RoleType.USER, "q2");
        agent.getMessages().add(u2);

        var synCall = Message.of(RoleType.ASSISTANT, null, null, null,
                List.of(FunctionCall.of("mc_1", "function", "memory_compress", "{}")), "");
        var synRes = Message.of(RoleType.TOOL, "summary of turn 1", "memory_compress", "mc_1", null);
        recorder.onCompressed(new CompressionSnapshot(false, List.of(synCall, synRes), List.of(u2)));

        agent.getMessages().clear();
        agent.getMessages().add(Message.of(RoleType.SYSTEM, "sys"));
        agent.getMessages().add(synCall);
        agent.getMessages().add(synRes);
        agent.getMessages().add(u2);
        agent.getMessages().add(Message.of(RoleType.ASSISTANT, "a2"));
        chatMessageService.finishTurn(sessionId, 4L, "a2");
        recorder.onTurnComplete(TurnCompleteEvent.of(sessionId, "a2"));

        assertEquals(4, messageStore.listBySession(sessionId).size());
        assertEquals(1, viewStore.listBySession(sessionId).size());
        assertEquals(SessionContextView.TYPE_AUTO_COMPRESSION, viewStore.listBySession(sessionId).getFirst().viewType);

        var rebuilt = newAgent();
        contextService.restoreHistory(rebuilt, sessionId);
        assertEquals(4, rebuilt.getMessages().size());
        assertEquals("summary of turn 1", rebuilt.getMessages().get(1).getJoinedTextContent());
        assertEquals("q2", rebuilt.getMessages().get(2).getJoinedTextContent());
        assertEquals("a2", rebuilt.getMessages().get(3).getJoinedTextContent());

        var preCompaction = projectAtCutoff(sessionId, turn1.lastLlmSeq);
        assertEquals(2, preCompaction.size());
        assertEquals("q1", preCompaction.get(0).getJoinedTextContent());
        assertEquals("a1", preCompaction.get(1).getJoinedTextContent());
    }

    @Test
    void ignoresFailedTurnAndItsMidTurnCompressionView() {
        var sessionId = "s-failed";
        var agent = newAgent();
        var recorder = newRecorder(sessionId, agent);

        runSimpleTurn(sessionId, agent, recorder, 2L, "q1", "a1");

        chatMessageService.addHistoryAndPendingUser(sessionId, 3L, "q2");
        recorder.onStatusChange(StatusChangeEvent.of(sessionId, SessionStatus.RUNNING));
        var u2 = Message.of(RoleType.USER, "q2");
        agent.getMessages().add(u2);
        var synCall = Message.of(RoleType.ASSISTANT, null, null, null,
                List.of(FunctionCall.of("mc_2", "function", "memory_compress", "{}")), "");
        var synRes = Message.of(RoleType.TOOL, "failed turn summary", "memory_compress", "mc_2", null);
        recorder.onCompressed(new CompressionSnapshot(false, List.of(synCall, synRes), List.of(u2)));
        chatMessageService.finishTurn(sessionId, 4L, "Error: boom");
        recorder.onError(ErrorEvent.of(sessionId, "boom", "ERR"));

        var turns = turnStore.listBySession(sessionId);
        assertEquals(2, turns.size());
        assertEquals(SessionContextTurn.STATUS_FAILED, turns.get(1).status);

        var rebuilt = newAgent();
        contextService.restoreHistory(rebuilt, sessionId);
        assertEquals(2, rebuilt.getMessages().size());
        assertEquals("q1", rebuilt.getMessages().get(0).getJoinedTextContent());
        assertEquals("a1", rebuilt.getMessages().get(1).getJoinedTextContent());
    }

    @Test
    void materializesLegacyBaselineWithoutHistoryGapOnFirstNewTurn() {
        var sessionId = "s-legacy";
        chatMessageService.seedLegacyHistory(sessionId, List.of(
                chatMessage(sessionId, 1L, "user", "legacy q1"),
                chatMessage(sessionId, 2L, "agent", "legacy a1"),
                chatMessage(sessionId, 3L, "user", "legacy q2"),
                chatMessage(sessionId, 4L, "agent", "legacy a2")
        ));
        var agent = newAgent();
        assertTrue(contextService.restoreHistory(agent, sessionId).isEmpty());
        agent.restoreHistory(List.of(
                Message.of(RoleType.USER, "legacy q1"),
                Message.of(RoleType.ASSISTANT, "legacy a1"),
                Message.of(RoleType.USER, "legacy q2"),
                Message.of(RoleType.ASSISTANT, "legacy a2")
        ));

        var recorder = newRecorder(sessionId, agent);
        runSimpleTurn(sessionId, agent, recorder, 6L, "new q3", "new a3");

        var turns = turnStore.listBySession(sessionId);
        assertEquals(3, turns.size());
        assertTrue(turns.get(0).isLegacyBaseline);
        assertEquals(2L, turns.get(0).displayAgentSeq);
        assertTrue(turns.get(1).isLegacyBaseline);
        assertEquals(4L, turns.get(1).displayAgentSeq);
        assertFalse(turns.get(2).isLegacyBaseline);
        assertEquals(6L, turns.get(2).displayAgentSeq);

        var rebuilt = newAgent();
        contextService.restoreHistory(rebuilt, sessionId);
        assertEquals(6, rebuilt.getMessages().size());
        assertEquals("legacy q1", rebuilt.getMessages().get(0).getJoinedTextContent());
        assertEquals("new a3", rebuilt.getMessages().get(5).getJoinedTextContent());
    }

    @Test
    void doesNotDuplicateInPlaceReplacedMessageEvenWhenWindowGrowsMidTurn() {
        var sessionId = "s-prune";
        var agent = newAgent();
        var recorder = newRecorder(sessionId, agent);

        runSimpleTurn(sessionId, agent, recorder, 2L, "q1", "a1");
        chatMessageService.addHistoryAndPendingUser(sessionId, 3L, "q2");
        recorder.onStatusChange(StatusChangeEvent.of(sessionId, SessionStatus.RUNNING));
        agent.getMessages().add(Message.of(RoleType.USER, "q2"));
        agent.getMessages().add(Message.of(RoleType.ASSISTANT, "a2"));

        var prunedCopy = Message.of(RoleType.USER, "q1 [pruned image]");
        prunedCopy.copyTrackingIdFrom(agent.getMessages().get(0));
        agent.getMessages().set(0, prunedCopy);

        chatMessageService.finishTurn(sessionId, 4L, "a2");
        recorder.onTurnComplete(TurnCompleteEvent.of(sessionId, "a2"));

        assertEquals(4, messageStore.listBySession(sessionId).size());
    }

    @Test
    void marksTurnFailedWhenMidTurnCompressionPersistenceFails() {
        var sessionId = "s-write-fail";
        var agent = newAgent();
        var recorder = newRecorder(sessionId, agent);

        runSimpleTurn(sessionId, agent, recorder, 2L, "q1", "a1");
        chatMessageService.addHistoryAndPendingUser(sessionId, 3L, "q2");
        recorder.onStatusChange(StatusChangeEvent.of(sessionId, SessionStatus.RUNNING));
        var u2 = Message.of(RoleType.USER, "q2");
        agent.getMessages().add(u2);

        messageStore.failNextBatch = true;
        var synCall = Message.of(RoleType.ASSISTANT, null, null, null,
                List.of(FunctionCall.of("mc_f", "function", "memory_compress", "{}")), "");
        var synRes = Message.of(RoleType.TOOL, "summary", "memory_compress", "mc_f", null);
        recorder.onCompressed(new CompressionSnapshot(false, List.of(synCall, synRes), List.of(u2)));

        agent.getMessages().clear();
        agent.getMessages().add(synCall);
        agent.getMessages().add(synRes);
        agent.getMessages().add(Message.of(RoleType.ASSISTANT, "a2"));
        chatMessageService.finishTurn(sessionId, 4L, "a2");
        recorder.onTurnComplete(TurnCompleteEvent.of(sessionId, "a2"));

        var turns = turnStore.listBySession(sessionId);
        assertEquals(2, turns.size());
        assertEquals(SessionContextTurn.STATUS_FAILED, turns.get(1).status);
        var rebuilt = newAgent();
        contextService.restoreHistory(rebuilt, sessionId);
        assertEquals(2, rebuilt.getMessages().size());
    }

    @Test
    void idleManualCompactAfterFailedTurnAnchorsOnLastCompletedTurnAndDropsFailedInput() {
        var sessionId = "s-manual-after-fail";
        var agent = newAgent();
        var recorder = newRecorder(sessionId, agent);

        runSimpleTurn(sessionId, agent, recorder, 2L, "q1", "a1");
        var turn1 = turnStore.listBySession(sessionId).getFirst();

        chatMessageService.addHistoryAndPendingUser(sessionId, 3L, "failed q2");
        recorder.onStatusChange(StatusChangeEvent.of(sessionId, SessionStatus.RUNNING));
        var failedUser = Message.of(RoleType.USER, "failed q2");
        agent.getMessages().add(failedUser);
        var synMidCall = Message.of(RoleType.ASSISTANT, null, null, null,
                List.of(FunctionCall.of("mc_mid", "function", "memory_compress", "{}")), "");
        var synMidRes = Message.of(RoleType.TOOL, "mid fail", "memory_compress", "mc_mid", null);
        recorder.onCompressed(new CompressionSnapshot(false, List.of(synMidCall, synMidRes), List.of(failedUser)));
        chatMessageService.finishTurn(sessionId, 4L, "Error: boom");
        recorder.onError(ErrorEvent.of(sessionId, "boom", "ERR"));

        var manualCall = Message.of(RoleType.ASSISTANT, null, null, null,
                List.of(FunctionCall.of("mc_manual", "function", "memory_compress", "{}")), "");
        var manualRes = Message.of(RoleType.TOOL, "manual summary of q1", "memory_compress", "mc_manual", null);
        recorder.onCompressed(new CompressionSnapshot(true, List.of(manualCall, manualRes), List.of(failedUser)));

        var manualView = viewStore.listBySession(sessionId).getLast();
        assertEquals(turn1.id, manualView.afterTurnId);
        assertEquals(turn1.lastLlmSeq, manualView.afterLlmSeq);
        assertEquals(SessionContextView.TYPE_MANUAL_COMPACT, manualView.viewType);

        var rebuilt = newAgent();
        contextService.restoreHistory(rebuilt, sessionId);
        assertEquals(2, rebuilt.getMessages().size());
        assertEquals("manual summary of q1", rebuilt.getMessages().get(1).getJoinedTextContent());
    }

    @Test
    void structuredRestoreThrowsOnCorruptionInsteadOfSilentlyFallingBack() {
        var sessionId = "s-fail-closed";
        var agent = newAgent();
        var recorder = newRecorder(sessionId, agent);
        runSimpleTurn(sessionId, agent, recorder, 2L, "q1", "a1");
        messageStore.failOnList = true;

        var brokenService = SessionContextService.forTest(turnStore, messageStore, viewStore, null, chatMessageService);
        assertTrue(brokenService.hasStructuredContext(sessionId));
        assertThrows(RuntimeException.class, () -> brokenService.restoreHistory(newAgent(), sessionId));
    }

    private SessionContextRecorder newRecorder(String sessionId, Agent agent) {
        return new SessionContextRecorder(sessionId, agent,
                new SessionContextRecorder.Deps(turnStore, messageStore, viewStore, null, chatMessageService));
    }

    private void runSimpleTurn(String sessionId, Agent agent, SessionContextRecorder recorder,
                               long agentSeq, String question, String answer) {
        chatMessageService.addHistoryAndPendingUser(sessionId, agentSeq - 1, question);
        recorder.onStatusChange(StatusChangeEvent.of(sessionId, SessionStatus.RUNNING));
        agent.getMessages().add(Message.of(RoleType.USER, question));
        agent.getMessages().add(Message.of(RoleType.ASSISTANT, answer));
        chatMessageService.finishTurn(sessionId, agentSeq, answer);
        recorder.onTurnComplete(TurnCompleteEvent.of(sessionId, answer));
    }

    private List<Message> projectAtCutoff(String sessionId, long cutoffLlmSeq) {
        var turns = turnStore.listBySession(sessionId).stream().map(SessionTurnRecord::toContextTurn).toList();
        var msgs = messageStore.listBySession(sessionId).stream().map(SessionLlmMessageRecord::toContextMessage).toList();
        var views = viewStore.listBySession(sessionId).stream().map(SessionContextViewRecord::toContextView).toList();
        return SessionContextProjector.project(turns, msgs, views, null, ContextProjectionOptions.forFork(cutoffLlmSeq, false));
    }

    private static final class FakeChatMessageService extends ChatMessageService {
        private final Map<String, List<ChatMessage>> historyBySession = new HashMap<>();
        private final Map<String, List<Long>> pendingUsers = new HashMap<>();
        private final Map<String, PersistedTurn> lastTurn = new HashMap<>();

        void seedLegacyHistory(String sessionId, List<ChatMessage> records) {
            historyBySession.computeIfAbsent(sessionId, k -> new ArrayList<>()).addAll(records);
        }

        void addHistoryAndPendingUser(String sessionId, long seq, String content) {
            historyBySession.computeIfAbsent(sessionId, k -> new ArrayList<>())
                    .add(chatMessage(sessionId, seq, "user", content));
            pendingUsers.computeIfAbsent(sessionId, k -> new ArrayList<>()).add(seq);
        }

        void finishTurn(String sessionId, long agentSeq, String content) {
            historyBySession.computeIfAbsent(sessionId, k -> new ArrayList<>())
                    .add(chatMessage(sessionId, agentSeq, "agent", content));
            var users = pendingUsers.remove(sessionId);
            lastTurn.put(sessionId, new PersistedTurn(users == null ? List.of() : List.copyOf(users), agentSeq));
        }

        @Override
        public List<ChatMessage> history(String sessionId) {
            return List.copyOf(historyBySession.getOrDefault(sessionId, List.of()));
        }

        @Override
        public PersistedTurn consumeLastPersistedTurn(String sessionId) {
            return lastTurn.remove(sessionId);
        }
    }

    private static final class InMemoryTurnStore implements SessionTurnStore {
        private final Map<String, List<SessionTurnRecord>> bySession = new HashMap<>();

        @Override
        public void insert(SessionTurnRecord turn) {
            bySession.computeIfAbsent(turn.sessionId, k -> new ArrayList<>()).add(turn);
        }

        @Override
        public void markCompleted(String sessionId, String turnId, TurnCompletion completion) {
            find(sessionId, turnId).ifPresent(t -> {
                t.status = SessionContextTurn.STATUS_COMPLETED;
                t.displayUserSeqsJson = completion.displayUserSeqsJson();
                t.displayAgentSeq = completion.displayAgentSeq();
                if (t.firstLlmSeq == null) t.firstLlmSeq = completion.firstLlmSeq();
                t.lastLlmSeq = completion.lastLlmSeq();
                t.completedAt = completion.completedAt();
            });
        }

        @Override
        public void markTerminal(String sessionId, String turnId, String status, ZonedDateTime completedAt) {
            find(sessionId, turnId).ifPresent(t -> {
                t.status = status;
                t.completedAt = completedAt;
            });
        }

        @Override
        public void markRewound(String sessionId, String turnId) {
            find(sessionId, turnId).ifPresent(t -> t.rewound = Boolean.TRUE);
        }

        @Override
        public long nextTurnSeq(String sessionId) {
            return bySession.getOrDefault(sessionId, List.of()).stream()
                    .mapToLong(t -> t.turnSeq)
                    .max().orElse(0L) + 1;
        }

        @Override
        public List<SessionTurnRecord> listBySession(String sessionId) {
            return List.copyOf(bySession.getOrDefault(sessionId, List.of()));
        }

        @Override
        public Optional<SessionTurnRecord> findByDisplayAgentSeq(String sessionId, long displayAgentSeq) {
            return bySession.getOrDefault(sessionId, List.of()).stream()
                    .filter(t -> t.displayAgentSeq != null && t.displayAgentSeq == displayAgentSeq)
                    .findFirst();
        }

        @Override
        public boolean hasAnyTurns(String sessionId) {
            return !bySession.getOrDefault(sessionId, List.of()).isEmpty();
        }

        @Override
        public void deleteBySession(String sessionId) {
            bySession.remove(sessionId);
        }

        private Optional<SessionTurnRecord> find(String sessionId, String turnId) {
            return bySession.getOrDefault(sessionId, List.of()).stream()
                    .filter(t -> t.id.equals(turnId))
                    .findFirst();
        }
    }

    private static final class InMemoryMessageStore implements SessionLlmMessageStore {
        private final Map<String, List<SessionLlmMessageRecord>> bySession = new HashMap<>();
        boolean failNextBatch;
        boolean failOnList;

        @Override
        public void insert(SessionLlmMessageRecord record) {
            bySession.computeIfAbsent(record.sessionId, k -> new ArrayList<>()).add(record);
        }

        @Override
        public void insertBatch(List<SessionLlmMessageRecord> records) {
            if (failNextBatch) {
                failNextBatch = false;
                throw new IllegalStateException("simulated db error");
            }
            for (var r : records) insert(r);
        }

        @Override
        public long nextSeq(String sessionId) {
            return bySession.getOrDefault(sessionId, List.of()).stream()
                    .mapToLong(r -> r.seq)
                    .max().orElse(0L) + 1;
        }

        @Override
        public List<SessionLlmMessageRecord> listBySession(String sessionId) {
            if (failOnList) throw new IllegalStateException("simulated read failure");
            return List.copyOf(bySession.getOrDefault(sessionId, List.of()));
        }

        @Override
        public void deleteBySession(String sessionId) {
            bySession.remove(sessionId);
        }
    }

    private static final class InMemoryViewStore implements SessionContextViewStore {
        private final Map<String, List<SessionContextViewRecord>> bySession = new HashMap<>();

        @Override
        public void insert(SessionContextViewRecord record) {
            bySession.computeIfAbsent(record.sessionId, k -> new ArrayList<>()).add(record);
        }

        @Override
        public long nextViewSeq(String sessionId) {
            return bySession.getOrDefault(sessionId, List.of()).stream()
                    .mapToLong(v -> v.viewSeq)
                    .max().orElse(0L) + 1;
        }

        @Override
        public List<SessionContextViewRecord> listBySession(String sessionId) {
            return List.copyOf(bySession.getOrDefault(sessionId, List.of()));
        }

        @Override
        public void invalidateAfter(String sessionId, String afterTurnId, Long fromLlmSeq) {
            for (var v : bySession.getOrDefault(sessionId, List.of())) {
                if (v.afterTurnId.equals(afterTurnId) || fromLlmSeq != null && v.afterLlmSeq >= fromLlmSeq) {
                    v.invalidatedByRewind = Boolean.TRUE;
                }
            }
        }

        @Override
        public void deleteBySession(String sessionId) {
            bySession.remove(sessionId);
        }
    }
}
