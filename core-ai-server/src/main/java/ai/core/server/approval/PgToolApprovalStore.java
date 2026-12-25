package ai.core.server.approval;

import ai.core.server.util.JsonSanitizer;
import core.framework.db.Database;
import core.framework.inject.Inject;

import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * PostgreSQL implementation of {@link ToolApprovalStore}.
 *
 * @author Stephen
 */
public class PgToolApprovalStore implements ToolApprovalStore {
    private static final String TABLE = "app.tool_approvals";
    private static final String SELECT = "SELECT approval_id, host_type, host_id, run_id, session_id, invocation_id, "
            + "a2a_task_id, agent_id, initiator_user_id, expected_approver_id, call_id, tool_name, tool_source_type, "
            + "tool_namespace, tool_display_source, matched_ref_id, canonical_args_json, args_sha256, status, "
            + "execution_state, decided_by, decided_channel, decided_key_id, decided_token_id, decided_ip, "
            + "decision_reason, decision_external_ref, business_guide_url, decided_at, execution_started_at, "
            + "executed_at, execution_error, wait_expires_at, on_wait_timeout, created_at, updated_at FROM " + TABLE;

    @Inject
    public Database database;

    private PgToolApprovalCheckpointDao checkpointDao;

    private PgToolApprovalCheckpointDao dao() {
        if (checkpointDao == null) checkpointDao = new PgToolApprovalCheckpointDao(database);
        return checkpointDao;
    }

    @Override
    public void insertApproval(ToolApprovalRecord approval) {
        database.execute("INSERT INTO " + TABLE
                        + " (approval_id, host_type, host_id, run_id, session_id, invocation_id, a2a_task_id, agent_id, "
                        + "initiator_user_id, expected_approver_id, call_id, tool_name, tool_source_type, tool_namespace, "
                        + "tool_display_source, matched_ref_id, canonical_args_json, args_sha256, status, execution_state, "
                        + "business_guide_url, wait_expires_at, on_wait_timeout, created_at, updated_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                approval.approvalId, approval.hostType.name(), approval.hostId, approval.runId, approval.sessionId,
                approval.invocationId, approval.a2aTaskId, approval.agentId, approval.initiatorUserId,
                approval.expectedApproverId, approval.callId, approval.toolName, approval.toolSourceType,
                approval.toolNamespace, approval.toolDisplaySource, approval.matchedRefId,
                JsonSanitizer.json(approval.canonicalArgsJson), approval.argsSha256,
                approval.status.name(), approval.executionState.name(), approval.businessGuideUrl,
                approval.waitExpiresAt,
                (approval.onWaitTimeout != null ? approval.onWaitTimeout : ApprovalWaitTimeoutAction.TERMINATE_TIMEOUT).name(),
                approval.createdAt, approval.updatedAt);
    }

    @Override
    public Optional<ToolApprovalRecord> findApproval(String approvalId) {
        return database.selectOne(SELECT + " WHERE approval_id = ?", PgToolApprovalRow.class, approvalId)
                .map(PgToolApprovalRowMapper::toApproval);
    }

    @Override
    public Optional<ToolApprovalRecord> findPendingByHost(ApprovalHostType hostType, String hostId) {
        return database.selectOne(SELECT + " WHERE host_type = ? AND host_id = ? AND status = ?",
                PgToolApprovalRow.class, hostType.name(), hostId, ToolApprovalStatus.PENDING.name())
                .map(PgToolApprovalRowMapper::toApproval);
    }

    @Override
    public Optional<ToolApprovalRecord> findPendingByHostAndCall(ApprovalHostType hostType, String hostId, String callId) {
        return database.selectOne(SELECT + " WHERE host_type = ? AND host_id = ? AND call_id = ? AND status = ?",
                PgToolApprovalRow.class, hostType.name(), hostId, callId, ToolApprovalStatus.PENDING.name())
                .map(PgToolApprovalRowMapper::toApproval);
    }

    @Override
    public List<ToolApprovalRecord> findByHost(ApprovalHostType hostType, String hostId) {
        return database.select(SELECT + " WHERE host_type = ? AND host_id = ? ORDER BY created_at DESC",
                PgToolApprovalRow.class, hostType.name(), hostId)
                .stream().map(PgToolApprovalRowMapper::toApproval).toList();
    }

    @Override
    public List<ToolApprovalRecord> listApprovals(ApprovalQuery query) {
        var sql = new StringBuilder(512).append(SELECT);
        var params = new ArrayList<>();
        appendQueryConditions(query, sql, params);
        sql.append(" ORDER BY created_at DESC LIMIT ? OFFSET ?");
        params.add(query.limit() <= 0 ? 50 : Math.min(query.limit(), 200));
        params.add(Math.max(query.offset(), 0));
        return database.select(sql.toString(), PgToolApprovalRow.class, params.toArray())
                .stream().map(PgToolApprovalRowMapper::toApproval).toList();
    }

    @Override
    public long countApprovals(ApprovalQuery query) {
        var sql = new StringBuilder("SELECT count(*) AS total FROM ").append(TABLE);
        var params = new ArrayList<>();
        appendQueryConditions(query, sql, params);
        return database.selectOne(sql.toString(), PgToolApprovalCountRow.class, params.toArray())
                .map(row -> row.total).orElse(0L);
    }

    @Override
    public boolean decidePending(String approvalId, ToolApprovalStatus newStatus, ToolExecutionState newExecutionState,
                                 DecisionAudit audit, ZonedDateTime now) {
        return database.execute("UPDATE " + TABLE
                        + " SET status = ?, execution_state = ?, decided_by = ?, decided_channel = ?, decided_key_id = ?, "
                        + "decided_token_id = ?, decided_ip = ?, decision_reason = ?, decision_external_ref = ?, "
                        + "decided_at = ?, updated_at = ? "
                        + "WHERE approval_id = ? AND status = ? AND (wait_expires_at IS NULL OR wait_expires_at > ?)",
                newStatus.name(), newExecutionState.name(), audit.decidedBy(), audit.channel().name(),
                audit.keyId(), audit.tokenId(), audit.ip(), JsonSanitizer.text(audit.reason()),
                JsonSanitizer.text(audit.externalRef()), now, now,
                approvalId, ToolApprovalStatus.PENDING.name(), now) > 0;
    }

    @Override
    public boolean expirePending(String approvalId, ZonedDateTime now) {
        return database.execute("UPDATE " + TABLE
                        + " SET status = ?, execution_state = ?, decided_channel = ?, decided_at = ?, updated_at = ? "
                        + "WHERE approval_id = ? AND status = ? AND wait_expires_at IS NOT NULL AND wait_expires_at <= ?",
                ToolApprovalStatus.EXPIRED.name(), ToolExecutionState.SKIPPED.name(),
                ApprovalChannel.SYSTEM_EXPIRY.name(), now, now,
                approvalId, ToolApprovalStatus.PENDING.name(), now) > 0;
    }

    @Override
    public boolean cancelPendingByHost(ApprovalHostType hostType, String hostId, String reason, ZonedDateTime now) {
        return database.execute("UPDATE " + TABLE
                        + " SET status = ?, execution_state = ?, decided_channel = ?, decision_reason = ?, "
                        + "decided_at = ?, updated_at = ? "
                        + "WHERE host_type = ? AND host_id = ? AND status = ?",
                ToolApprovalStatus.CANCELLED.name(), ToolExecutionState.SKIPPED.name(),
                ApprovalChannel.SYSTEM_CANCEL.name(), JsonSanitizer.text(reason), now, now,
                hostType.name(), hostId, ToolApprovalStatus.PENDING.name()) > 0;
    }

    @Override
    public boolean markExecutionStarting(String approvalId, ZonedDateTime now) {
        return database.execute("UPDATE " + TABLE
                        + " SET execution_state = ?, execution_started_at = ?, updated_at = ? "
                        + "WHERE approval_id = ? AND status = ? AND execution_state = ?",
                ToolExecutionState.EXECUTING.name(), now, now,
                approvalId, ToolApprovalStatus.APPROVED.name(), ToolExecutionState.NOT_STARTED.name()) > 0;
    }

    @Override
    public boolean markExecutionFinished(String approvalId, ZonedDateTime now) {
        return database.execute("UPDATE " + TABLE
                        + " SET execution_state = ?, executed_at = ?, updated_at = ? "
                        + "WHERE approval_id = ? AND execution_state = ?",
                ToolExecutionState.EXECUTED.name(), now, now,
                approvalId, ToolExecutionState.EXECUTING.name()) > 0;
    }

    @Override
    public boolean markExecutionUnknown(String approvalId, String error, ZonedDateTime now) {
        return database.execute("UPDATE " + TABLE
                        + " SET execution_state = ?, execution_error = ?, updated_at = ? "
                        + "WHERE approval_id = ? AND execution_state = ?",
                ToolExecutionState.EXECUTION_UNKNOWN.name(), JsonSanitizer.text(error), now,
                approvalId, ToolExecutionState.EXECUTING.name()) > 0;
    }

    @Override
    public boolean markExecutionSkipped(String approvalId, String error, ZonedDateTime now) {
        return database.execute("UPDATE " + TABLE
                        + " SET execution_state = ?, execution_error = ?, updated_at = ? "
                        + "WHERE approval_id = ? AND execution_state = ?",
                ToolExecutionState.SKIPPED.name(), JsonSanitizer.text(error), now,
                approvalId, ToolExecutionState.NOT_STARTED.name()) > 0;
    }

    @Override
    public List<ToolApprovalRecord> findExpiredPendingApprovals(ZonedDateTime now, int limit) {
        return database.select(SELECT + " WHERE status = ? AND wait_expires_at IS NOT NULL AND wait_expires_at <= ? "
                        + "ORDER BY wait_expires_at ASC LIMIT ?",
                PgToolApprovalRow.class, ToolApprovalStatus.PENDING.name(), now, limit)
                .stream().map(PgToolApprovalRowMapper::toApproval).toList();
    }

    @Override
    public void insertToken(ToolApprovalTokenRecord token) {
        dao().insertToken(token);
    }

    @Override
    public Optional<ToolApprovalTokenRecord> findTokenByHash(String tokenHash) {
        return dao().findTokenByHash(tokenHash);
    }

    @Override
    public long countActiveTokens(String approvalId, ZonedDateTime now) {
        return dao().countActiveTokens(approvalId, now);
    }

    @Override
    public boolean consumeToken(String tokenId, ZonedDateTime now) {
        return dao().consumeToken(tokenId, now);
    }

    @Override
    public int revokeAllActiveTokens(String approvalId, ZonedDateTime now) {
        return dao().revokeAllActiveTokens(approvalId, now);
    }

    @Override
    public void upsertCheckpoint(ToolApprovalCheckpointRecord checkpoint) {
        dao().upsertCheckpoint(checkpoint);
    }

    @Override
    public Optional<ToolApprovalCheckpointRecord> findCheckpoint(ApprovalHostType hostType, String hostId) {
        return dao().findCheckpoint(hostType, hostId);
    }

    @Override
    public boolean markCheckpointReady(ApprovalHostType hostType, String hostId, String approvalId, ZonedDateTime now) {
        return dao().markCheckpointReady(hostType, hostId, approvalId, now);
    }

    @Override
    public boolean markCheckpointTerminal(ApprovalHostType hostType, String hostId, CheckpointResumeState state,
                                          String lastError, ZonedDateTime now) {
        return dao().markCheckpointTerminal(hostType, hostId, state, lastError, now);
    }

    @Override
    public List<HostKey> findReadyCheckpoints(int limit) {
        return dao().findReadyCheckpoints(limit);
    }

    @Override
    public Optional<ToolApprovalCheckpointRecord> claimReadyCheckpoint(ApprovalHostType hostType, String hostId,
                                                                       String ownerPod, int leaseSeconds, ZonedDateTime now) {
        return dao().claimReadyCheckpoint(hostType, hostId, ownerPod, leaseSeconds, now);
    }

    @Override
    public boolean renewCheckpointLease(ApprovalHostType hostType, String hostId, String ownerPod, long epoch, int leaseSeconds) {
        return dao().renewCheckpointLease(hostType, hostId, ownerPod, epoch, leaseSeconds);
    }

    @Override
    public List<ToolApprovalCheckpointRecord> findExpiredClaimedCheckpoints(ZonedDateTime now, int limit) {
        return dao().findExpiredClaimedCheckpoints(now, limit);
    }

    @Override
    public boolean releaseExpiredClaimToReady(ApprovalHostType hostType, String hostId, long epoch, String error, ZonedDateTime now) {
        return dao().releaseExpiredClaimToReady(hostType, hostId, epoch, error, now);
    }

    @Override
    public boolean markExpiredClaimFailed(ApprovalHostType hostType, String hostId, long epoch, String error, ZonedDateTime now) {
        return dao().markExpiredClaimFailed(hostType, hostId, epoch, error, now);
    }

    @Override
    public int cleanupTerminalCheckpoints(ZonedDateTime olderThan) {
        return dao().cleanupTerminalCheckpoints(olderThan);
    }

    @Override
    public int cleanupExpiredTokens(ZonedDateTime olderThan) {
        return dao().cleanupExpiredTokens(olderThan);
    }

    private void appendQueryConditions(ApprovalQuery query, StringBuilder sql, List<Object> params) {
        var where = new ArrayList<String>();
        if (query.expectedApproverId() != null) {
            where.add("expected_approver_id = ?");
            params.add(query.expectedApproverId());
        }
        if (query.status() != null) {
            where.add("status = ?");
            params.add(query.status().name());
        }
        if (query.hostType() != null) {
            where.add("host_type = ?");
            params.add(query.hostType().name());
        }
        if (query.agentId() != null) {
            where.add("agent_id = ?");
            params.add(query.agentId());
        }
        if (!where.isEmpty()) {
            sql.append(" WHERE ").append(String.join(" AND ", where));
        }
    }
}
