package ai.core.server.run;

import ai.core.server.domain.AgentRunRequestRecord;
import core.framework.db.Database;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.ZonedDateTime;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * @author Lim Chen
 */
class PgAgentRunIdempotencyStoreUnitTest {
    private static final String SCOPE = " WHERE caller_user_id = ? AND agent_id = ? AND idempotency_key = ?";
    private static final String NOT_WAITING_APPROVAL = " AND NOT EXISTS (SELECT 1 FROM app.agent_runs r "
            + "WHERE r.id = app.agent_run_requests.run_id AND r.status = ?)";
    private final PgAgentRunIdempotencyStore store = new PgAgentRunIdempotencyStore();
    private final ZonedDateTime now = ZonedDateTime.now();

    PgAgentRunIdempotencyStoreUnitTest() {
        store.database = mock(Database.class);
    }

    @Test
    void insertAndExpiryReplacementAreAtomicAndScoped() {
        var request = new AgentRunRequestRecord();
        request.id = "receipt";
        request.callerUserId = "user";
        request.agentId = "agent";
        request.idempotencyKey = "key";
        request.payloadHash = "hash";
        request.runId = "run";
        request.createdAt = now;
        request.expiresAt = now.plusHours(24);
        when(store.database.execute(contains("ON CONFLICT (caller_user_id, agent_id, idempotency_key) DO NOTHING"),
            eq("receipt"), eq("user"), eq("agent"), eq("key"), eq("hash"), eq("run"), eq(now), eq(request.expiresAt))).thenReturn(1, 0);
        when(store.database.execute(contains(SCOPE + " AND expires_at <= ?"),
            eq("receipt"), eq("hash"), eq("run"), eq(now), eq(request.expiresAt), eq("user"), eq("agent"), eq("key"), eq(now),
            eq("WAITING_APPROVAL"))).thenReturn(0, 1);

        assertTrue(store.tryInsert(request));
        assertFalse(store.tryInsert(request));
        assertFalse(store.replaceIfExpired(request, now));
        assertTrue(store.replaceIfExpired(request, now));
    }

    @Test
    void findBindsFullKeyAndMapsReceipt() {
        var row = new PgAgentRunIdempotencyRow();
        row.id = "receipt";
        row.callerUserId = "user";
        row.agentId = "agent";
        row.idempotencyKey = "key";
        row.payloadHash = "hash";
        row.runId = "run";
        row.createdAt = now;
        row.expiresAt = now.plusHours(24);
        when(store.database.selectOne(contains("FROM app.agent_run_requests" + SCOPE),
            eq(PgAgentRunIdempotencyRow.class), eq("user"), eq("agent"), eq("key"))).thenReturn(Optional.of(row));

        var request = store.find("user", "agent", "key").orElseThrow();
        assertEquals(row.id, request.id);
        assertEquals(row.callerUserId, request.callerUserId);
        assertEquals(row.agentId, request.agentId);
        assertEquals(row.idempotencyKey, request.idempotencyKey);
        assertEquals(row.payloadHash, request.payloadHash);
        assertEquals(row.runId, request.runId);
        assertEquals(now, request.createdAt);
        assertEquals(row.expiresAt, request.expiresAt);
        assertTrue(store.find("other", "agent", "key").isEmpty());
    }

    @Test
    void rollbackCannotDeleteAnotherRunAndCleanupOnlyRemovesExpiredRows() {
        when(store.database.execute("DELETE FROM app.agent_run_requests" + SCOPE + " AND run_id = ?",
            "user", "agent", "key", "run")).thenReturn(1);
        when(store.database.execute("DELETE FROM app.agent_run_requests WHERE expires_at <= ?" + NOT_WAITING_APPROVAL,
            now, "WAITING_APPROVAL")).thenReturn(2);

        assertFalse(store.deleteByKeyAndRunId("user", "agent", "key", "old"));
        assertTrue(store.deleteByKeyAndRunId("user", "agent", "key", "run"));
        assertEquals(2, store.deleteExpired(now));
    }

    @Test
    void expiryCleanupAndReplacementGuardWaitingApprovalRuns() {
        var request = new AgentRunRequestRecord();
        request.id = "receipt-2";
        request.callerUserId = "user";
        request.agentId = "agent";
        request.idempotencyKey = "key";
        request.payloadHash = "hash";
        request.runId = "run-2";
        request.createdAt = now;
        request.expiresAt = now.plusHours(24);
        when(store.database.execute(anyString(), any(Object[].class))).thenReturn(0);

        assertFalse(store.replaceIfExpired(request, now));
        assertEquals(0, store.deleteExpired(now));

        var sqlCaptor = ArgumentCaptor.forClass(String.class);
        var paramsCaptor = ArgumentCaptor.forClass(Object[].class);
        verify(store.database, times(2)).execute(sqlCaptor.capture(), paramsCaptor.capture());
        for (var sql : sqlCaptor.getAllValues()) {
            assertTrue(sql.contains("NOT EXISTS"));
            assertTrue(sql.contains("app.agent_runs"));
            assertTrue(sql.contains("r.status = ?"));
            assertFalse(sql.contains("'"));
        }
        for (var params : paramsCaptor.getAllValues()) {
            assertEquals("WAITING_APPROVAL", params[params.length - 1]);
        }
    }
}
