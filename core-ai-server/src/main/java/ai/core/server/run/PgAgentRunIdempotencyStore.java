package ai.core.server.run;

import ai.core.server.domain.AgentRunRequestRecord;
import ai.core.server.domain.RunStatus;
import core.framework.db.Database;
import core.framework.inject.Inject;

import java.time.ZonedDateTime;
import java.util.Optional;

/**
 * @author Lim Chen
 */
public class PgAgentRunIdempotencyStore implements AgentRunIdempotencyStore {
    private static final String COLUMNS = "id, caller_user_id, agent_id, idempotency_key, payload_hash, run_id, created_at, expires_at";
    private static final String SCOPE = " WHERE caller_user_id = ? AND agent_id = ? AND idempotency_key = ?";

    private static final String NOT_WAITING_APPROVAL = " AND NOT EXISTS (SELECT 1 FROM app.agent_runs r "
            + "WHERE r.id = app.agent_run_requests.run_id AND r.status = ?)";

    @Inject
    public Database database;

    @Override
    public boolean tryInsert(AgentRunRequestRecord request) {
        return database.execute("INSERT INTO app.agent_run_requests (" + COLUMNS + ") VALUES (?, ?, ?, ?, ?, ?, ?, ?) "
                + "ON CONFLICT (caller_user_id, agent_id, idempotency_key) DO NOTHING",
            request.id, request.callerUserId, request.agentId, request.idempotencyKey, request.payloadHash,
            request.runId, request.createdAt, request.expiresAt) > 0;
    }

    @Override
    public Optional<AgentRunRequestRecord> find(String callerUserId, String agentId, String idempotencyKey) {
        return database.selectOne("SELECT " + COLUMNS + " FROM app.agent_run_requests" + SCOPE,
            PgAgentRunIdempotencyRow.class, callerUserId, agentId, idempotencyKey).map(this::toRecord);
    }

    @Override
    public boolean replaceIfExpired(AgentRunRequestRecord request, ZonedDateTime now) {
        return database.execute("UPDATE app.agent_run_requests SET id = ?, payload_hash = ?, run_id = ?, created_at = ?, expires_at = ?"
                + SCOPE + " AND expires_at <= ?" + NOT_WAITING_APPROVAL,
            request.id, request.payloadHash, request.runId, request.createdAt, request.expiresAt,
            request.callerUserId, request.agentId, request.idempotencyKey, now, RunStatus.WAITING_APPROVAL.name()) > 0;
    }

    @Override
    public boolean deleteByKeyAndRunId(String callerUserId, String agentId, String idempotencyKey, String runId) {
        return database.execute("DELETE FROM app.agent_run_requests" + SCOPE + " AND run_id = ?",
            callerUserId, agentId, idempotencyKey, runId) > 0;
    }

    @Override
    public int deleteExpired(ZonedDateTime now) {
        return database.execute("DELETE FROM app.agent_run_requests WHERE expires_at <= ?" + NOT_WAITING_APPROVAL,
            now, RunStatus.WAITING_APPROVAL.name());
    }

    private AgentRunRequestRecord toRecord(PgAgentRunIdempotencyRow row) {
        var request = new AgentRunRequestRecord();
        request.id = row.id;
        request.callerUserId = row.callerUserId;
        request.agentId = row.agentId;
        request.idempotencyKey = row.idempotencyKey;
        request.payloadHash = row.payloadHash;
        request.runId = row.runId;
        request.createdAt = row.createdAt;
        request.expiresAt = row.expiresAt;
        return request;
    }
}
