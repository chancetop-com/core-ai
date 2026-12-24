package ai.core.server.session.context;

import ai.core.llm.domain.Message;
import ai.core.llm.domain.RoleType;
import ai.core.session.context.MessageSerializer;
import ai.core.session.context.SessionContextTurn;
import ai.core.session.context.SessionContextView;
import core.framework.internal.db.DatabaseImpl;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.sql.DriverManager;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * @author xander
 */
@EnabledIfEnvironmentVariable(named = "CORE_AI_PG_TEST_URL", matches = ".+")
@SuppressFBWarnings("REC_CATCH_EXCEPTION")
class PgSessionContextStoresTest {
    private static final DatabaseImpl DATABASE = database();

    private static DatabaseImpl database() {
        var database = new DatabaseImpl("session-context-test");
        database.url(System.getenv("CORE_AI_PG_TEST_URL"));
        database.user = System.getenv().getOrDefault("CORE_AI_PG_TEST_USER", "core_ai");
        database.password = System.getenv().getOrDefault("CORE_AI_PG_TEST_PASSWORD", "core_ai");
        database.view(PgSessionLongRow.class);
        database.view(PgSessionTurnRow.class);
        database.view(PgSessionLlmMessageRow.class);
        database.view(PgSessionContextViewRow.class);
        createTables();
        return database;
    }

    private static void createTables() {
        try (var connection = DriverManager.getConnection(
                System.getenv("CORE_AI_PG_TEST_URL"),
                System.getenv().getOrDefault("CORE_AI_PG_TEST_USER", "core_ai"),
                System.getenv().getOrDefault("CORE_AI_PG_TEST_PASSWORD", "core_ai"));
             var statement = connection.createStatement()) {
            statement.execute("CREATE SCHEMA IF NOT EXISTS app");
            statement.execute("CREATE TABLE IF NOT EXISTS app.session_turns ("
                    + "id TEXT PRIMARY KEY, session_id TEXT NOT NULL, turn_seq BIGINT NOT NULL, "
                    + "status TEXT NOT NULL CHECK (status IN ('RUNNING', 'COMPLETED', 'CANCELLED', 'FAILED')), "
                    + "display_user_seqs_json TEXT, display_agent_seq BIGINT, first_llm_seq BIGINT, last_llm_seq BIGINT, "
                    + "rewound BOOLEAN NOT NULL DEFAULT FALSE, is_legacy_baseline BOOLEAN NOT NULL DEFAULT FALSE, "
                    + "created_at TIMESTAMPTZ NOT NULL DEFAULT now(), completed_at TIMESTAMPTZ, "
                    + "CONSTRAINT uq_session_turns_session_seq UNIQUE (session_id, turn_seq), "
                    + "CONSTRAINT uq_session_turns_session_id_id UNIQUE (session_id, id), "
                    + "CONSTRAINT ck_session_turns_completed CHECK ("
                    + "status <> 'COMPLETED' OR (display_agent_seq IS NOT NULL AND last_llm_seq IS NOT NULL AND completed_at IS NOT NULL)))");
            statement.execute("CREATE TABLE IF NOT EXISTS app.session_llm_messages ("
                    + "id TEXT PRIMARY KEY, session_id TEXT NOT NULL, turn_id TEXT NOT NULL, seq BIGINT NOT NULL, "
                    + "role TEXT NOT NULL CHECK (role IN ('SYSTEM', 'USER', 'ASSISTANT', 'TOOL')), "
                    + "schema_version INTEGER NOT NULL, payload_json TEXT NOT NULL, blob_ref TEXT, "
                    + "inherited BOOLEAN NOT NULL DEFAULT FALSE, created_at TIMESTAMPTZ NOT NULL DEFAULT now(), "
                    + "CONSTRAINT uq_session_llm_messages_session_seq UNIQUE (session_id, seq), "
                    + "CONSTRAINT fk_session_llm_messages_turn FOREIGN KEY (session_id, turn_id) REFERENCES app.session_turns (session_id, id))");
            statement.execute("CREATE TABLE IF NOT EXISTS app.session_context_views ("
                    + "id TEXT PRIMARY KEY, session_id TEXT NOT NULL, view_seq BIGINT NOT NULL, after_turn_id TEXT NOT NULL, "
                    + "after_llm_seq BIGINT NOT NULL, view_type TEXT NOT NULL CHECK (view_type IN ('AUTO_COMPRESSION', 'FORCE_COMPRESSION', 'MANUAL_COMPACT')), "
                    + "synthetic_messages_json TEXT NOT NULL, kept_message_ids_json TEXT NOT NULL, "
                    + "invalidated_by_rewind BOOLEAN NOT NULL DEFAULT FALSE, created_at TIMESTAMPTZ NOT NULL DEFAULT now(), "
                    + "CONSTRAINT uq_session_context_views_session_seq UNIQUE (session_id, view_seq), "
                    + "CONSTRAINT fk_session_context_views_turn FOREIGN KEY (session_id, after_turn_id) REFERENCES app.session_turns (session_id, id))");
        } catch (Exception e) {
            throw new IllegalStateException("failed to initialize session context test schema", e);
        }
    }

    @AfterAll
    static void closeDatabase() {
        DATABASE.close();
    }

    private PgSessionTurnStore turnStore;
    private PgSessionLlmMessageStore messageStore;
    private PgSessionContextViewStore viewStore;

    @BeforeEach
    void setUp() {
        turnStore = new PgSessionTurnStore();
        turnStore.database = DATABASE;
        messageStore = new PgSessionLlmMessageStore();
        messageStore.database = DATABASE;
        viewStore = new PgSessionContextViewStore();
        viewStore.database = DATABASE;
        try (var connection = DriverManager.getConnection(
                System.getenv("CORE_AI_PG_TEST_URL"),
                System.getenv().getOrDefault("CORE_AI_PG_TEST_USER", "core_ai"),
                System.getenv().getOrDefault("CORE_AI_PG_TEST_PASSWORD", "core_ai"));
             var statement = connection.createStatement()) {
            statement.execute("TRUNCATE app.session_context_views, app.session_llm_messages, app.session_turns");
        } catch (Exception e) {
            throw new IllegalStateException("failed to reset session context test tables", e);
        }
    }

    @Test
    void roundTripsTurnsMessagesAndViews() {
        var sessionId = "sess-" + UUID.randomUUID();
        assertFalse(turnStore.hasAnyTurns(sessionId));
        assertEquals(1L, turnStore.nextTurnSeq(sessionId));
        assertEquals(1L, messageStore.nextSeq(sessionId));
        assertEquals(1L, viewStore.nextViewSeq(sessionId));

        var turnId = insertRunningTurn(sessionId);
        var assistantMsgId = insertTurnMessagesAndCommit(sessionId, turnId);
        insertAndRewindView(sessionId, turnId, assistantMsgId);
    }

    private String insertRunningTurn(String sessionId) {
        var turn = new SessionTurnRecord();
        turn.id = UUID.randomUUID().toString();
        turn.sessionId = sessionId;
        turn.turnSeq = 1L;
        turn.status = SessionContextTurn.STATUS_RUNNING;
        turn.createdAt = ZonedDateTime.now();
        turnStore.insert(turn);
        assertTrue(turnStore.hasAnyTurns(sessionId));
        return turn.id;
    }

    private String insertTurnMessagesAndCommit(String sessionId, String turnId) {
        var userMsg = new SessionLlmMessageRecord();
        userMsg.id = UUID.randomUUID().toString();
        userMsg.sessionId = sessionId;
        userMsg.turnId = turnId;
        userMsg.seq = 1L;
        userMsg.role = RoleType.USER;
        userMsg.payloadJson = MessageSerializer.toJson(Message.of(RoleType.USER, "hello"));

        var assistantMsg = new SessionLlmMessageRecord();
        assistantMsg.id = UUID.randomUUID().toString();
        assistantMsg.sessionId = sessionId;
        assistantMsg.turnId = turnId;
        assistantMsg.seq = 2L;
        assistantMsg.role = RoleType.ASSISTANT;
        assistantMsg.payloadJson = MessageSerializer.toJson(Message.of(RoleType.ASSISTANT, "world"));

        messageStore.insertBatch(List.of(userMsg, assistantMsg));
        assertEquals(3L, messageStore.nextSeq(sessionId));
        assertEquals(2, messageStore.listBySession(sessionId).size());

        turnStore.markCompleted(sessionId, turnId, new SessionTurnStore.TurnCompletion("[1]", 2L, 1L, 2L, ZonedDateTime.now()));
        var found = turnStore.findByDisplayAgentSeq(sessionId, 2L).orElseThrow();
        assertEquals(SessionContextTurn.STATUS_COMPLETED, found.status);
        assertEquals(1L, found.firstLlmSeq);
        assertEquals(2L, found.lastLlmSeq);
        return assistantMsg.id;
    }

    private void insertAndRewindView(String sessionId, String turnId, String assistantMsgId) {
        var view = new SessionContextViewRecord();
        view.id = UUID.randomUUID().toString();
        view.sessionId = sessionId;
        view.viewSeq = 1L;
        view.afterTurnId = turnId;
        view.afterLlmSeq = 2L;
        view.viewType = SessionContextView.TYPE_AUTO_COMPRESSION;
        view.syntheticMessagesJson = MessageSerializer.toJsonList(List.of(Message.of(RoleType.USER, "summary")));
        view.keptMessageIdsJson = MessageSerializer.toStringListJson(List.of(assistantMsgId));
        viewStore.insert(view);
        assertEquals(2L, viewStore.nextViewSeq(sessionId));
        assertFalse(viewStore.listBySession(sessionId).getFirst().invalidatedByRewind);

        turnStore.markRewound(sessionId, turnId);
        viewStore.invalidateAfter(sessionId, turnId, 1L);
        assertTrue(turnStore.listBySession(sessionId).getFirst().rewound);
        assertTrue(viewStore.listBySession(sessionId).getFirst().invalidatedByRewind);
    }
}
