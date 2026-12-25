package ai.core.server.approval;

import ai.core.server.util.JsonSanitizer;
import core.framework.db.Database;

import java.time.ZonedDateTime;
import java.util.List;
import java.util.Optional;

/**
 * PostgreSQL helper for {@code app.tool_approval_checkpoints} and {@code app.tool_approval_tokens}.
 *
 * @author Stephen
 */
final class PgToolApprovalCheckpointDao {
    private static final String TOKEN_TABLE = "app.tool_approval_tokens";
    private static final String CHECKPOINT_TABLE = "app.tool_approval_checkpoints";
    private static final String SELECT_TOKEN = "SELECT token_id, approval_id, token_hash, issued_by, issued_channel, "
            + "expires_at, consumed_at, revoked_at, created_at FROM " + TOKEN_TABLE;
    private static final String SELECT_CHECKPOINT = "SELECT host_type, host_id, run_id, session_id, invocation_id, a2a_task_id, "
            + "session_turn_id, session_command_mode, approval_id, checkpoint_version, original_input, agent_persistence_json, "
            + "harness_state_json, definition_snapshot_json, pending_call_json, remaining_calls_json, runtime_variables_json, "
            + "attachments_json, channel_target_json, turns_used, active_elapsed_ms, paused_at, token_input, token_output, "
            + "token_cached, cost_usd, parent_trace_id, parent_span_id, resume_state, resume_owner_pod, resume_lease_until, "
            + "resume_epoch, resume_attempts, last_error, created_at, updated_at FROM " + CHECKPOINT_TABLE;

    private final Database database;

    PgToolApprovalCheckpointDao(Database database) {
        this.database = database;
    }

    void insertToken(ToolApprovalTokenRecord token) {
        database.execute("INSERT INTO " + TOKEN_TABLE
                        + " (token_id, approval_id, token_hash, issued_by, issued_channel, expires_at, consumed_at, revoked_at, created_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
                token.tokenId, token.approvalId, token.tokenHash, token.issuedBy, token.issuedChannel,
                token.expiresAt, token.consumedAt, token.revokedAt, token.createdAt);
    }

    Optional<ToolApprovalTokenRecord> findTokenByHash(String tokenHash) {
        return database.selectOne(SELECT_TOKEN + " WHERE token_hash = ?", PgToolApprovalTokenRow.class, tokenHash)
                .map(PgToolApprovalRowMapper::toToken);
    }

    long countActiveTokens(String approvalId, ZonedDateTime now) {
        return database.selectOne("SELECT count(*) AS total FROM " + TOKEN_TABLE
                        + " WHERE approval_id = ? AND consumed_at IS NULL AND revoked_at IS NULL AND expires_at > ?",
                PgToolApprovalCountRow.class, approvalId, now)
                .map(row -> row.total).orElse(0L);
    }

    boolean consumeToken(String tokenId, ZonedDateTime now) {
        return database.execute("UPDATE " + TOKEN_TABLE + " SET consumed_at = ? "
                        + "WHERE token_id = ? AND consumed_at IS NULL AND revoked_at IS NULL AND expires_at > ?",
                now, tokenId, now) > 0;
    }

    int revokeAllActiveTokens(String approvalId, ZonedDateTime now) {
        return database.execute("UPDATE " + TOKEN_TABLE + " SET revoked_at = ? "
                        + "WHERE approval_id = ? AND consumed_at IS NULL AND revoked_at IS NULL",
                now, approvalId);
    }

    void upsertCheckpoint(ToolApprovalCheckpointRecord cp) {
        database.execute("INSERT INTO " + CHECKPOINT_TABLE
                        + " (host_type, host_id, run_id, session_id, invocation_id, a2a_task_id, session_turn_id, session_command_mode, "
                        + "approval_id, checkpoint_version, original_input, agent_persistence_json, harness_state_json, "
                        + "definition_snapshot_json, pending_call_json, remaining_calls_json, runtime_variables_json, attachments_json, "
                        + "channel_target_json, turns_used, active_elapsed_ms, paused_at, token_input, token_output, token_cached, "
                        + "cost_usd, parent_trace_id, parent_span_id, resume_state, resume_owner_pod, resume_lease_until, "
                        + "resume_epoch, resume_attempts, last_error, created_at, updated_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?) "
                        + "ON CONFLICT (host_type, host_id) DO UPDATE SET "
                        + "invocation_id = EXCLUDED.invocation_id, a2a_task_id = EXCLUDED.a2a_task_id, "
                        + "session_turn_id = EXCLUDED.session_turn_id, session_command_mode = EXCLUDED.session_command_mode, "
                        + "approval_id = EXCLUDED.approval_id, checkpoint_version = EXCLUDED.checkpoint_version, "
                        + "original_input = EXCLUDED.original_input, agent_persistence_json = EXCLUDED.agent_persistence_json, "
                        + "harness_state_json = EXCLUDED.harness_state_json, definition_snapshot_json = EXCLUDED.definition_snapshot_json, "
                        + "pending_call_json = EXCLUDED.pending_call_json, remaining_calls_json = EXCLUDED.remaining_calls_json, "
                        + "runtime_variables_json = EXCLUDED.runtime_variables_json, attachments_json = EXCLUDED.attachments_json, "
                        + "channel_target_json = EXCLUDED.channel_target_json, turns_used = EXCLUDED.turns_used, "
                        + "active_elapsed_ms = EXCLUDED.active_elapsed_ms, paused_at = EXCLUDED.paused_at, "
                        + "token_input = EXCLUDED.token_input, token_output = EXCLUDED.token_output, token_cached = EXCLUDED.token_cached, "
                        + "cost_usd = EXCLUDED.cost_usd, parent_trace_id = EXCLUDED.parent_trace_id, parent_span_id = EXCLUDED.parent_span_id, "
                        + "resume_state = EXCLUDED.resume_state, resume_owner_pod = NULL, resume_lease_until = NULL, "
                        + "resume_attempts = 0, last_error = NULL, updated_at = EXCLUDED.updated_at",
                cp.hostType.name(), cp.hostId, cp.runId, cp.sessionId, cp.invocationId, cp.a2aTaskId,
                cp.sessionTurnId, cp.sessionCommandMode, cp.approvalId,
                cp.checkpointVersion != null ? cp.checkpointVersion : 1,
                JsonSanitizer.text(cp.originalInput),
                JsonSanitizer.json(cp.agentPersistenceJson),
                JsonSanitizer.json(cp.harnessStateJson != null ? cp.harnessStateJson : "{}"),
                JsonSanitizer.json(cp.definitionSnapshotJson),
                JsonSanitizer.json(cp.pendingCallJson),
                JsonSanitizer.json(cp.remainingCallsJson != null ? cp.remainingCallsJson : "[]"),
                JsonSanitizer.json(cp.runtimeVariablesJson != null ? cp.runtimeVariablesJson : "{}"),
                JsonSanitizer.json(cp.attachmentsJson),
                JsonSanitizer.json(cp.channelTargetJson),
                cp.turnsUsed != null ? cp.turnsUsed : 0,
                cp.activeElapsedMs != null ? cp.activeElapsedMs : 0L,
                cp.pausedAt,
                cp.tokenInput != null ? cp.tokenInput : 0L,
                cp.tokenOutput != null ? cp.tokenOutput : 0L,
                cp.tokenCached != null ? cp.tokenCached : 0L,
                cp.costUsd != null ? cp.costUsd : 0.0,
                cp.parentTraceId, cp.parentSpanId,
                cp.resumeState.name(), cp.resumeOwnerPod, cp.resumeLeaseUntil,
                cp.resumeEpoch != null ? cp.resumeEpoch : 0L,
                cp.resumeAttempts != null ? cp.resumeAttempts : 0,
                JsonSanitizer.text(cp.lastError), cp.createdAt, cp.updatedAt);
    }

    Optional<ToolApprovalCheckpointRecord> findCheckpoint(ApprovalHostType hostType, String hostId) {
        return database.selectOne(SELECT_CHECKPOINT + " WHERE host_type = ? AND host_id = ?",
                PgToolApprovalCheckpointRow.class, hostType.name(), hostId)
                .map(PgToolApprovalRowMapper::toCheckpoint);
    }

    boolean markCheckpointReady(ApprovalHostType hostType, String hostId, String approvalId, ZonedDateTime now) {
        return database.execute("UPDATE " + CHECKPOINT_TABLE
                        + " SET resume_state = ?, resume_owner_pod = NULL, resume_lease_until = NULL, updated_at = ? "
                        + "WHERE host_type = ? AND host_id = ? AND approval_id = ? AND resume_state = ?",
                CheckpointResumeState.READY.name(), now, hostType.name(), hostId, approvalId,
                CheckpointResumeState.WAITING.name()) > 0;
    }

    boolean markCheckpointTerminal(ApprovalHostType hostType, String hostId, CheckpointResumeState state,
                                   String lastError, ZonedDateTime now) {
        return database.execute("UPDATE " + CHECKPOINT_TABLE
                        + " SET resume_state = ?, resume_owner_pod = NULL, resume_lease_until = NULL, last_error = ?, updated_at = ? "
                        + "WHERE host_type = ? AND host_id = ? AND resume_state IN (?, ?, ?)",
                state.name(), JsonSanitizer.text(lastError), now, hostType.name(), hostId,
                CheckpointResumeState.WAITING.name(), CheckpointResumeState.READY.name(), CheckpointResumeState.CLAIMED.name()) > 0;
    }

    List<ToolApprovalStore.HostKey> findReadyCheckpoints(int limit) {
        return database.select("SELECT host_type, host_id FROM " + CHECKPOINT_TABLE
                        + " WHERE resume_state = ? AND invocation_id IS NULL ORDER BY updated_at ASC LIMIT ?",
                PgToolApprovalHostKeyRow.class, CheckpointResumeState.READY.name(), limit)
                .stream().map(r -> new ToolApprovalStore.HostKey(ApprovalHostType.valueOf(r.hostType), r.hostId)).toList();
    }

    Optional<ToolApprovalCheckpointRecord> claimReadyCheckpoint(ApprovalHostType hostType, String hostId,
                                                                String ownerPod, int leaseSeconds, ZonedDateTime now) {
        int updated = database.execute("UPDATE " + CHECKPOINT_TABLE
                        + " SET resume_state = ?, resume_owner_pod = ?, "
                        + "resume_lease_until = ? + make_interval(secs => ?), "
                        + "resume_epoch = resume_epoch + 1, resume_attempts = resume_attempts + 1, updated_at = ? "
                        + "WHERE host_type = ? AND host_id = ? AND resume_state = ? AND invocation_id IS NULL",
                CheckpointResumeState.CLAIMED.name(), ownerPod, now, leaseSeconds, now,
                hostType.name(), hostId, CheckpointResumeState.READY.name());
        if (updated == 0) return Optional.empty();
        return findCheckpoint(hostType, hostId);
    }

    boolean renewCheckpointLease(ApprovalHostType hostType, String hostId, String ownerPod, long epoch, int leaseSeconds) {
        return database.execute("UPDATE " + CHECKPOINT_TABLE
                        + " SET resume_lease_until = now() + make_interval(secs => ?), updated_at = now() "
                        + "WHERE host_type = ? AND host_id = ? AND resume_state = ? AND resume_owner_pod = ? AND resume_epoch = ?",
                leaseSeconds, hostType.name(), hostId, CheckpointResumeState.CLAIMED.name(), ownerPod, epoch) > 0;
    }

    List<ToolApprovalCheckpointRecord> findExpiredClaimedCheckpoints(ZonedDateTime now, int limit) {
        return database.select(SELECT_CHECKPOINT + " WHERE resume_state = ? AND invocation_id IS NULL "
                        + "AND resume_lease_until IS NOT NULL AND resume_lease_until <= ? ORDER BY resume_lease_until ASC LIMIT ?",
                PgToolApprovalCheckpointRow.class, CheckpointResumeState.CLAIMED.name(), now, limit)
                .stream().map(PgToolApprovalRowMapper::toCheckpoint).toList();
    }

    boolean releaseExpiredClaimToReady(ApprovalHostType hostType, String hostId, long epoch, String error, ZonedDateTime now) {
        return database.execute("UPDATE " + CHECKPOINT_TABLE
                        + " SET resume_state = ?, resume_owner_pod = NULL, resume_lease_until = NULL, last_error = ?, updated_at = ? "
                        + "WHERE host_type = ? AND host_id = ? AND resume_state = ? AND resume_epoch = ?",
                CheckpointResumeState.READY.name(), JsonSanitizer.text(error), now,
                hostType.name(), hostId, CheckpointResumeState.CLAIMED.name(), epoch) > 0;
    }

    boolean markExpiredClaimFailed(ApprovalHostType hostType, String hostId, long epoch, String error, ZonedDateTime now) {
        return database.execute("UPDATE " + CHECKPOINT_TABLE
                        + " SET resume_state = ?, resume_owner_pod = NULL, resume_lease_until = NULL, last_error = ?, updated_at = ? "
                        + "WHERE host_type = ? AND host_id = ? AND resume_state = ? AND resume_epoch = ?",
                CheckpointResumeState.FAILED.name(), JsonSanitizer.text(error), now,
                hostType.name(), hostId, CheckpointResumeState.CLAIMED.name(), epoch) > 0;
    }

    int cleanupTerminalCheckpoints(ZonedDateTime olderThan) {
        return database.execute("UPDATE " + CHECKPOINT_TABLE
                        + " SET agent_persistence_json = ?, harness_state_json = ?, definition_snapshot_json = ?, "
                        + "pending_call_json = ?, remaining_calls_json = ?, attachments_json = NULL, updated_at = now() "
                        + "WHERE resume_state IN (?, ?, ?) AND updated_at < ? "
                        + "AND NOT EXISTS (SELECT 1 FROM app.tool_approvals a WHERE a.approval_id = " + CHECKPOINT_TABLE
                        + ".approval_id AND a.status = ?)",
                "{}", "{}", "{}", "{}", "[]",
                CheckpointResumeState.COMPLETED.name(), CheckpointResumeState.FAILED.name(), CheckpointResumeState.CANCELLED.name(),
                olderThan, ToolApprovalStatus.PENDING.name());
    }

    int cleanupExpiredTokens(ZonedDateTime olderThan) {
        return database.execute("DELETE FROM " + TOKEN_TABLE
                        + " WHERE (expires_at < ? OR consumed_at < ? OR revoked_at < ?)",
                olderThan, olderThan, olderThan);
    }
}
