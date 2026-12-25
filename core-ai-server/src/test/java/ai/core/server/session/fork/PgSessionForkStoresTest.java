package ai.core.server.session.fork;

import ai.core.agent.Agent;
import ai.core.api.server.session.ForkSessionRequest;
import ai.core.llm.domain.Message;
import ai.core.llm.domain.RoleType;
import ai.core.server.PgSchemaMigrator;
import ai.core.server.agent.AgentDefinitionStore;
import ai.core.server.apiuser.PermissionService;
import ai.core.server.domain.ChatMessage;
import ai.core.server.domain.ChatSession;
import ai.core.server.domain.SessionShare;
import ai.core.server.messaging.PgCommandQueue;
import ai.core.server.messaging.PgCommandRow;
import ai.core.server.messaging.SessionCommand;
import ai.core.server.messaging.TurnStateRegistry;
import ai.core.server.session.ChatSessionQuery;
import ai.core.server.session.PgChatMessageCountRow;
import ai.core.server.session.PgChatMessageRow;
import ai.core.server.session.PgChatMessageSeqRow;
import ai.core.server.session.PgChatMessageStore;
import ai.core.server.session.PgChatSessionCountRow;
import ai.core.server.session.PgChatSessionRow;
import ai.core.server.session.PgChatSessionStore;
import ai.core.server.session.SessionRegistry;
import ai.core.server.session.context.PgSessionContextViewRow;
import ai.core.server.session.context.PgSessionContextViewStore;
import ai.core.server.session.context.PgSessionLlmMessageRow;
import ai.core.server.session.context.PgSessionLlmMessageStore;
import ai.core.server.session.context.PgSessionLongRow;
import ai.core.server.session.context.PgSessionTurnRow;
import ai.core.server.session.context.PgSessionTurnStore;
import ai.core.server.session.context.SessionContextService;
import ai.core.server.session.context.SessionContextViewRecord;
import ai.core.server.session.context.SessionLlmMessageRecord;
import ai.core.server.session.context.SessionTurnRecord;
import ai.core.server.session.context.SessionTurnStore;
import ai.core.server.share.PgSessionShareRow;
import ai.core.server.share.PgSessionShareStore;
import ai.core.session.context.MessageSerializer;
import ai.core.session.context.SessionContextTurn;
import ai.core.session.context.SessionContextView;
import core.framework.internal.db.DatabaseImpl;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.time.ZonedDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Real PostgreSQL integration tests running Flyway V1..V81 and exercising every SQL statement and
 * row mapping used by session context persistence, session fork, share allow-fork, and command
 * queue cancellation through core-ng {@link DatabaseImpl}.
 *
 * @author xander
 */
@EnabledIfEnvironmentVariable(named = "CORE_AI_PG_TEST_URL", matches = ".+")
class PgSessionForkStoresTest {
    private static final DatabaseImpl DATABASE = createDatabase();

    private static DatabaseImpl createDatabase() {
        var url = System.getenv("CORE_AI_PG_TEST_URL");
        var user = System.getenv().getOrDefault("CORE_AI_PG_TEST_USER", "core_ai");
        var password = System.getenv().getOrDefault("CORE_AI_PG_TEST_PASSWORD", "core_ai");
        PgSchemaMigrator.migrateMain(url, user, password);

        var db = new DatabaseImpl("session-fork-pg-test");
        db.url(url);
        db.user = user;
        db.password = password;
        db.view(PgSessionLongRow.class);
        db.view(PgSessionTurnRow.class);
        db.view(PgSessionLlmMessageRow.class);
        db.view(PgSessionContextViewRow.class);
        db.view(PgSessionForkIdempotencyRow.class);
        db.view(PgChatSessionRow.class);
        db.view(PgChatSessionCountRow.class);
        db.view(PgChatMessageRow.class);
        db.view(PgChatMessageCountRow.class);
        db.view(PgChatMessageSeqRow.class);
        db.view(PgSessionShareRow.class);
        db.view(PgCommandRow.class);
        return db;
    }

    @AfterAll
    static void closeDatabase() {
        DATABASE.close();
    }

    private PgSessionTurnStore turnStore;
    private PgSessionLlmMessageStore llmStore;
    private PgSessionContextViewStore viewStore;
    private PgSessionForkIdempotencyStore idempotencyStore;
    private PgChatSessionStore sessionStore;
    private PgChatMessageStore messageStore;
    private PgSessionShareStore shareStore;
    private PgCommandQueue commandQueue;

    @BeforeEach
    void setUp() {
        turnStore = new PgSessionTurnStore();
        SessionForkTestDoubles.injectField(turnStore, "database", DATABASE);
        llmStore = new PgSessionLlmMessageStore();
        SessionForkTestDoubles.injectField(llmStore, "database", DATABASE);
        viewStore = new PgSessionContextViewStore();
        SessionForkTestDoubles.injectField(viewStore, "database", DATABASE);
        idempotencyStore = new PgSessionForkIdempotencyStore();
        SessionForkTestDoubles.injectField(idempotencyStore, "database", DATABASE);
        sessionStore = new PgChatSessionStore();
        SessionForkTestDoubles.injectField(sessionStore, "database", DATABASE);
        messageStore = new PgChatMessageStore();
        SessionForkTestDoubles.injectField(messageStore, "database", DATABASE);
        shareStore = new PgSessionShareStore();
        SessionForkTestDoubles.injectField(shareStore, "database", DATABASE);
        commandQueue = new PgCommandQueue();
        commandQueue.database = DATABASE;
    }

    @Test
    void exercisesTurnAndLlmSqlAgainstRealPostgres() {
        var sessionId = "pg-ctx-" + UUID.randomUUID();
        assertFalse(turnStore.hasAnyTurns(sessionId));
        assertEquals(1L, turnStore.nextTurnSeq(sessionId));
        assertEquals(1L, llmStore.nextSeq(sessionId));

        var now = ZonedDateTime.now();
        var turn = runningTurn(sessionId, 1L, now);
        turnStore.insert(turn);
        assertTrue(turnStore.hasAnyTurns(sessionId));
        assertEquals(2L, turnStore.nextTurnSeq(sessionId));

        var m1 = llmRecord(sessionId, turn.id, 1L, RoleType.USER, "draw a puppy", now);
        var m2 = llmRecord(sessionId, turn.id, 2L, RoleType.ASSISTANT, "generated a golden retriever", now);
        llmStore.insertBatch(List.of(m1, m2));
        assertEquals(3L, llmStore.nextSeq(sessionId));
        assertEquals(2, llmStore.listBySession(sessionId).size());

        turnStore.markCompleted(sessionId, turn.id, new SessionTurnStore.TurnCompletion("[1]", 2L, 1L, 2L, now));
        assertTrue(turnStore.findByDisplayAgentSeq(sessionId, 2L).isPresent());
        turnStore.markRewound(sessionId, turn.id);
        assertEquals(Boolean.TRUE, turnStore.listBySession(sessionId).getFirst().rewound);

        llmStore.deleteBySession(sessionId);
        turnStore.deleteBySession(sessionId);
        assertFalse(turnStore.hasAnyTurns(sessionId));
    }

    @Test
    void exercisesContextViewAndIdempotencySqlAgainstRealPostgres() {
        var sessionId = "pg-view-" + UUID.randomUUID();
        var now = ZonedDateTime.now();
        var turn = runningTurn(sessionId, 1L, now);
        turnStore.insert(turn);
        var msg = llmRecord(sessionId, turn.id, 1L, RoleType.USER, "hello", now);
        llmStore.insert(msg);

        assertEquals(1L, viewStore.nextViewSeq(sessionId));
        var view = new SessionContextViewRecord();
        view.id = UUID.randomUUID().toString();
        view.sessionId = sessionId;
        view.viewSeq = 1L;
        view.afterTurnId = turn.id;
        view.afterLlmSeq = 1L;
        view.viewType = SessionContextView.TYPE_AUTO_COMPRESSION;
        view.syntheticMessagesJson = MessageSerializer.toJsonList(List.of(Message.of(RoleType.USER, "summary")));
        view.keptMessageIdsJson = MessageSerializer.toStringListJson(List.of(msg.id));
        view.createdAt = now;
        viewStore.insert(view);

        assertEquals(2L, viewStore.nextViewSeq(sessionId));
        viewStore.invalidateAfter(sessionId, turn.id, 1L);
        assertEquals(Boolean.TRUE, viewStore.listBySession(sessionId).getFirst().invalidatedByRewind);

        var idem = new SessionForkIdempotencyStore.Record(
                "user-1", sessionId, "key-1", "hash-1", "child-1", "{\"sessionId\":\"child-1\"}", now);
        assertTrue(idempotencyStore.insertIfAbsent(idem));
        assertFalse(idempotencyStore.insertIfAbsent(idem));
        assertEquals("child-1", idempotencyStore.find("user-1", sessionId, "key-1").orElseThrow().childSessionId());
    }

    @Test
    void exercisesLegacyForkAndContextRestoreAndCommandQueueOnRealPostgres() {
        var now = ZonedDateTime.now();
        var sourceId = "pg-legacy-" + UUID.randomUUID();
        var userId = "user-" + UUID.randomUUID();
        var agentId = "agent-" + UUID.randomUUID();
        var source = seedLegacySession(sourceId, userId, agentId, now);

        var forkService = buildForkService(source, userId, agentId);
        var req = new ForkSessionRequest();
        req.prompt = "what did I ask above?";
        var forked = forkService.fork(new SessionForkService.ForkCommand(
                sourceId, userId, null, "chat", "idem-1", req, true));
        assertNotNull(forked.sessionId);
        assertEquals(Boolean.TRUE, forked.promptDispatched);
        assertEquals(sourceId, sessionStore.get(forked.sessionId).orElseThrow().forkedFromSessionId);

        var contextService = new SessionContextService();
        SessionForkTestDoubles.injectField(contextService, "turnStore", turnStore);
        SessionForkTestDoubles.injectField(contextService, "messageStore", llmStore);
        SessionForkTestDoubles.injectField(contextService, "viewStore", viewStore);
        assertTrue(contextService.hasStructuredContext(forked.sessionId));

        var agent = mock(Agent.class);
        var restored = contextService.restoreHistory(agent, forked.sessionId).orElseThrow();
        assertEquals(2, restored.size());
        verify(agent).restorePersistedState(anyList(), any());

        var claimed = commandQueue.claim("pod-test", 10);
        assertTrue(claimed.stream().anyMatch(c -> forked.sessionId.equals(c.command().sessionId())));
        assertTrue(commandQueue.hasProcessingSendMessage(forked.sessionId));
        for (var c : claimed) commandQueue.complete(c.id(), "pod-test");

        commandQueue.publish(SessionCommand.sendMessage(forked.sessionId, userId, "pending", null)
                .withRequestId("req-cancel-1"), null);
        assertEquals(1, commandQueue.cancelPendingForSession(forked.sessionId, userId));
    }

    @Test
    void exercisesInternalDerivedFilteringAndShareAllowForkOnRealPostgres() {
        var now = ZonedDateTime.now();
        var sourceId = "pg-share-" + UUID.randomUUID();
        var userId = "user-" + UUID.randomUUID();
        var internalChild = new ChatSession();
        internalChild.id = "pg-internal-" + UUID.randomUUID();
        internalChild.userId = userId;
        internalChild.source = "chat";
        internalChild.internalAccessScope = ChatSession.SCOPE_INTERNAL_DERIVED;
        internalChild.createdAt = now;
        internalChild.lastMessageAt = now;
        assertTrue(sessionStore.insertIfAbsent(internalChild));

        var visibleQuery = new ChatSessionQuery();
        visibleQuery.userId = userId;
        assertFalse(sessionStore.find(visibleQuery).stream().anyMatch(s -> internalChild.id.equals(s.id)));
        visibleQuery.includeInternalDerived = true;
        assertTrue(sessionStore.find(visibleQuery).stream().anyMatch(s -> internalChild.id.equals(s.id)));

        var share = buildShare(sourceId, userId, now);
        assertTrue(shareStore.replace(share, null));
        assertTrue(shareStore.lockForShareByToken(share.token).isPresent());
        assertTrue(shareStore.updateAllowFork(sourceId, share.id, true, now));
        assertEquals(Boolean.TRUE, shareStore.getByToken(share.token).orElseThrow().allowFork);
        assertTrue(shareStore.updateAllowFork(sourceId, share.id, false, now));
        assertEquals(Boolean.FALSE, shareStore.getByToken(share.token).orElseThrow().allowFork);
        shareStore.revoke(sourceId, share.id, now);
        assertFalse(shareStore.updateAllowFork(sourceId, share.id, true, now));
    }

    private SessionTurnRecord runningTurn(String sessionId, long turnSeq, ZonedDateTime now) {
        var turn = new SessionTurnRecord();
        turn.id = UUID.randomUUID().toString();
        turn.sessionId = sessionId;
        turn.turnSeq = turnSeq;
        turn.status = SessionContextTurn.STATUS_RUNNING;
        turn.createdAt = now;
        return turn;
    }

    private SessionLlmMessageRecord llmRecord(String sessionId, String turnId, long seq, RoleType role,
                                              String content, ZonedDateTime now) {
        var record = new SessionLlmMessageRecord();
        record.id = UUID.randomUUID().toString();
        record.sessionId = sessionId;
        record.turnId = turnId;
        record.seq = seq;
        record.role = role;
        record.payloadJson = MessageSerializer.toJson(Message.of(role, content));
        record.createdAt = now;
        return record;
    }

    private ChatSession seedLegacySession(String sourceId, String userId, String agentId, ZonedDateTime now) {
        var source = new ChatSession();
        source.id = sourceId;
        source.userId = userId;
        source.agentId = agentId;
        source.source = "chat";
        source.title = "draw a puppy";
        source.messageCount = 2L;
        source.createdAt = now;
        source.lastMessageAt = now;
        assertTrue(sessionStore.insertIfAbsent(source));
        assertTrue(messageStore.insertIfAbsent(chatMessage(sourceId, 1L, "user", "generate a puppy image", now)));
        assertTrue(messageStore.insertIfAbsent(chatMessage(sourceId, 2L, "agent", "golden retriever puppy generated", now)));
        return source;
    }

    private ChatMessage chatMessage(String sessionId, long seq, String role, String content, ZonedDateTime now) {
        var msg = new ChatMessage();
        msg.id = UUID.randomUUID().toString();
        msg.sessionId = sessionId;
        msg.seq = seq;
        msg.role = role;
        msg.content = content;
        msg.createdAt = now;
        return msg;
    }

    private SessionForkService buildForkService(ChatSession source, String userId, String agentId) {
        var registry = mock(SessionRegistry.class);
        when(registry.requireUserVisible(source.id, userId)).thenReturn(source);
        var agentStore = mock(AgentDefinitionStore.class);
        when(agentStore.get(agentId)).thenReturn(Optional.of(SessionForkTestDoubles.agentDef(agentId, userId)));
        var turnStates = mock(TurnStateRegistry.class);
        when(turnStates.liveness(source.id)).thenReturn(TurnStateRegistry.TurnLiveness.NOT_RUNNING);
        return SessionForkService.withDeps(new SessionForkService.Deps(
                registry, sessionStore, messageStore, turnStore, llmStore, viewStore, null, null,
                idempotencyStore, commandQueue, turnStates, agentStore, mock(PermissionService.class), null, null));
    }

    private SessionShare buildShare(String sourceId, String userId, ZonedDateTime now) {
        var share = new SessionShare();
        share.id = UUID.randomUUID().toString();
        share.sessionId = sourceId;
        share.ownerUserId = userId;
        share.token = "t" + UUID.randomUUID().toString().replace("-", "") + "0123456789";
        share.maxMessageSeq = 2L;
        share.messageCount = 2L;
        share.createdAt = now;
        share.expiresAt = now.plusDays(7);
        share.traceIds = List.of();
        share.files = List.of();
        share.allowFork = Boolean.FALSE;
        return share;
    }
}
