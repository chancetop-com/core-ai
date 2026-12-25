package ai.core.server.async;

import ai.core.api.server.async.AsyncInvocationStatus;
import ai.core.server.util.JsonSanitizer;
import core.framework.db.Database;
import core.framework.inject.Inject;

import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;

/**
 * PostgreSQL implementation of {@link AsyncInvocationStore}.
 *
 * @author xander
 */
public class PgAsyncInvocationStore implements AsyncInvocationStore {
    private static final String TABLE = "app.async_invocation";
    private static final String COLUMNS = "id, business_user_id, effective_user_id, source, request_id, request_hash, "
            + "correlation_id, target_type, target_id, notify_mode, result_topic, run_id, trace_id, state, "
            + "state_version, epoch, owner_instance, lease_until, attempts, available_at, deadline_at, "
            + "execution_started_at, cancel_requested_at, finished_at, output, output_file_id, output_truncated, "
            + "error_code, error_message, retryable, effects_may_have_occurred, token_input, token_output, "
            + "metadata_json::text AS metadata_json, artifacts_json::text AS artifacts_json, "
            + "dispatch_payload::text AS dispatch_payload, created_at, retain_until";
    private static final String SELECT = "SELECT " + COLUMNS + " FROM " + TABLE;
    private static final String SELECT_CLAIM = SELECT
            + " WHERE business_user_id = ? AND state = ? AND available_at <= now() "
            + "AND (deadline_at IS NULL OR deadline_at > now()) "
            + "ORDER BY created_at ASC, id ASC LIMIT 1 FOR UPDATE SKIP LOCKED";

    private static String sanitizeJson(String json) {
        return json == null ? null : JsonSanitizer.json(json);
    }

    private static void appendListConditions(String businessUserId, String effectiveUserId, String correlationId,
                                             AsyncInvocationStatus status, StringBuilder sql, List<Object> params) {
        sql.append(" WHERE business_user_id = ?");
        params.add(businessUserId);
        if (effectiveUserId != null) {
            sql.append(" AND effective_user_id = ?");
            params.add(effectiveUserId);
        }
        if (correlationId != null && !correlationId.isBlank()) {
            sql.append(" AND correlation_id = ?");
            params.add(correlationId);
        }
        if (status != null) {
            sql.append(" AND state = ?");
            params.add(status.name());
        }
    }

    @Inject
    public Database database;

    @Override
    public Optional<AsyncInvocation> findById(String id) {
        return database.selectOne(SELECT + " WHERE id = ?", PgAsyncInvocationRow.class, id)
                .map(PgAsyncInvocationMapper::toDomain);
    }

    @Override
    public Optional<AsyncInvocation> findByRunId(String runId) {
        return database.selectOne(SELECT + " WHERE run_id = ?", PgAsyncInvocationRow.class, runId)
                .map(PgAsyncInvocationMapper::toDomain);
    }

    @Override
    public Optional<AsyncInvocation> findByIdempotencyKey(String businessUserId, String effectiveUserId, String requestId) {
        return database.selectOne(SELECT + " WHERE business_user_id = ? AND effective_user_id = ? AND request_id = ?",
                        PgAsyncInvocationRow.class, businessUserId, effectiveUserId, requestId)
                .map(PgAsyncInvocationMapper::toDomain);
    }

    @Override
    public List<AsyncInvocation> list(String businessUserId, String effectiveUserId, String correlationId,
                                      AsyncInvocationStatus status, int limit) {
        var sql = new StringBuilder(512).append(SELECT);
        var params = new ArrayList<>();
        appendListConditions(businessUserId, effectiveUserId, correlationId, status, sql, params);
        sql.append(" ORDER BY created_at DESC, id ASC LIMIT ?");
        params.add(limit <= 0 ? 20 : Math.min(limit, 100));
        return database.select(sql.toString(), PgAsyncInvocationRow.class, params.toArray())
                .stream().map(PgAsyncInvocationMapper::toDomain).toList();
    }

    @Override
    public long count(String businessUserId, String effectiveUserId, String correlationId, AsyncInvocationStatus status) {
        var sql = new StringBuilder(256).append("SELECT count(*) AS total FROM ").append(TABLE);
        var params = new ArrayList<>();
        appendListConditions(businessUserId, effectiveUserId, correlationId, status, sql, params);
        return database.selectOne(sql.toString(), PgAsyncCountRow.class, params.toArray())
                .map(row -> row.total).orElse(0L);
    }

    @Override
    public long countQueuedByBusiness(String businessUserId) {
        return database.selectOne("SELECT count(*) AS total FROM " + TABLE + " WHERE business_user_id = ? AND state = ?",
                        PgAsyncCountRow.class, businessUserId, AsyncInvocationStatus.QUEUED.name())
                .map(row -> row.total).orElse(0L);
    }

    @Override
    public long countInflightByBusiness(String businessUserId) {
        return database.selectOne("SELECT count(*) AS total FROM " + TABLE
                        + " WHERE business_user_id = ? AND state IN (?, ?, ?)",
                        PgAsyncCountRow.class, businessUserId,
                        AsyncInvocationStatus.LEASED.name(),
                        AsyncInvocationStatus.RUNNING.name(),
                        AsyncInvocationStatus.CANCEL_REQUESTED.name())
                .map(row -> row.total).orElse(0L);
    }

    @Override
    public long countByStates(List<AsyncInvocationStatus> statuses) {
        if (statuses == null || statuses.isEmpty()) return 0L;
        var placeholders = String.join(", ", Collections.nCopies(statuses.size(), "?"));
        var params = statuses.stream().map(Enum::name).toArray();
        return database.selectOne("SELECT count(*) AS total FROM " + TABLE + " WHERE state IN (" + placeholders + ")",
                        PgAsyncCountRow.class, params)
                .map(row -> row.total != null ? row.total : 0L)
                .orElse(0L);
    }

    @Override
    public boolean insertIfAbsent(AsyncInvocation invocation) {
        var now = invocation.createdAt != null ? invocation.createdAt : ZonedDateTime.now();
        var availableAt = invocation.availableAt != null ? invocation.availableAt : now;
        return database.execute("INSERT INTO " + TABLE + " ("
                        + "id, business_user_id, effective_user_id, source, request_id, request_hash, correlation_id, "
                        + "target_type, target_id, notify_mode, result_topic, run_id, trace_id, state, state_version, "
                        + "epoch, attempts, available_at, deadline_at, finished_at, output_truncated, error_code, "
                        + "error_message, retryable, effects_may_have_occurred, metadata_json, dispatch_payload, created_at"
                        + ") VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?::jsonb, ?::jsonb, ?) "
                        + "ON CONFLICT (business_user_id, effective_user_id, request_id) DO NOTHING",
                invocation.id,
                invocation.businessUserId,
                invocation.effectiveUserId,
                invocation.source,
                invocation.requestId,
                invocation.requestHash,
                invocation.correlationId,
                invocation.targetType.name(),
                invocation.targetId,
                invocation.notifyMode.name(),
                invocation.resultTopic,
                invocation.runId,
                invocation.traceId,
                invocation.state.name(),
                invocation.stateVersion != null ? invocation.stateVersion : 1,
                invocation.epoch != null ? invocation.epoch : 0L,
                invocation.attempts != null ? invocation.attempts : 0,
                availableAt,
                invocation.deadlineAt,
                invocation.finishedAt,
                Boolean.TRUE.equals(invocation.outputTruncated),
                invocation.errorCode,
                JsonSanitizer.text(invocation.errorMessage),
                invocation.retryable,
                Boolean.TRUE.equals(invocation.effectsMayHaveOccurred),
                sanitizeJson(invocation.metadataJson),
                sanitizeJson(invocation.dispatchPayload),
                now) > 0;
    }

    @Override
    public List<String> findReadyBusinessIds(int limit) {
        return database.select("SELECT DISTINCT business_user_id AS value FROM " + TABLE
                        + " WHERE state = ? AND available_at <= now() AND (deadline_at IS NULL OR deadline_at > now()) "
                        + "ORDER BY business_user_id ASC LIMIT ?",
                        PgAsyncStringRow.class, AsyncInvocationStatus.QUEUED.name(), limit)
                .stream().map(row -> row.value).toList();
    }

    @Override
    public Optional<AsyncInvocation> claimNextForBusiness(String businessUserId, String ownerInstance, int leaseSeconds) {
        try (var transaction = database.beginTransaction()) {
            var candidate = database.selectOne(SELECT_CLAIM, PgAsyncInvocationRow.class,
                    businessUserId, AsyncInvocationStatus.QUEUED.name());
            if (candidate.isEmpty()) {
                transaction.commit();
                return Optional.empty();
            }
            var row = candidate.get();
            int updated = database.execute("UPDATE " + TABLE + " SET state = ?, state_version = state_version + 1, "
                            + "epoch = epoch + 1, owner_instance = ?, lease_until = now() + make_interval(secs => ?), "
                            + "attempts = attempts + 1 WHERE id = ? AND state = ?",
                    AsyncInvocationStatus.LEASED.name(), ownerInstance, leaseSeconds, row.id,
                    AsyncInvocationStatus.QUEUED.name());
            if (updated == 0) {
                transaction.commit();
                return Optional.empty();
            }
            var claimed = database.selectOne(SELECT + " WHERE id = ?", PgAsyncInvocationRow.class, row.id)
                    .map(PgAsyncInvocationMapper::toDomain);
            transaction.commit();
            return claimed;
        }
    }

    @Override
    public boolean markRunning(String id, String ownerInstance, long epoch, int leaseSeconds, ZonedDateTime startedAt) {
        return database.execute("UPDATE " + TABLE + " SET state = ?, state_version = state_version + 1, "
                        + "execution_started_at = ?, lease_until = now() + make_interval(secs => ?) "
                        + "WHERE id = ? AND owner_instance = ? AND epoch = ? AND state = ?",
                AsyncInvocationStatus.RUNNING.name(), startedAt, leaseSeconds, id, ownerInstance, epoch,
                AsyncInvocationStatus.LEASED.name()) > 0;
    }

    @Override
    public LeaseRenewalResult renewLease(String id, String ownerInstance, long epoch, int leaseSeconds) {
        int updated = database.execute("UPDATE " + TABLE + " SET lease_until = now() + make_interval(secs => ?) "
                        + "WHERE id = ? AND owner_instance = ? AND epoch = ? AND state IN (?, ?)",
                leaseSeconds, id, ownerInstance, epoch,
                AsyncInvocationStatus.RUNNING.name(), AsyncInvocationStatus.CANCEL_REQUESTED.name());
        if (updated == 0) return LeaseRenewalResult.LOST;
        var state = database.selectOne("SELECT state AS value FROM " + TABLE + " WHERE id = ? AND epoch = ?",
                PgAsyncStringRow.class, id, epoch).map(row -> row.value).orElse(null);
        if (AsyncInvocationStatus.CANCEL_REQUESTED.name().equals(state)) {
            return LeaseRenewalResult.CANCEL_REQUESTED;
        }
        return LeaseRenewalResult.RENEWED;
    }

    @Override
    public boolean cancelQueued(String id, ZonedDateTime finishedAt) {
        return database.execute("UPDATE " + TABLE + " SET state = ?, state_version = state_version + 1, "
                        + "cancel_requested_at = COALESCE(cancel_requested_at, ?), finished_at = ?, "
                        + "error_code = ?, error_message = ?, retryable = ?, dispatch_payload = NULL "
                        + "WHERE id = ? AND state = ?",
                AsyncInvocationStatus.CANCELLED.name(), finishedAt, finishedAt,
                AsyncErrorCodes.CANCELLED, "cancelled before execution started", Boolean.FALSE,
                id, AsyncInvocationStatus.QUEUED.name()) > 0;
    }

    @Override
    public boolean requestCancelActive(String id, ZonedDateTime cancelRequestedAt) {
        return database.execute("UPDATE " + TABLE + " SET state = ?, state_version = state_version + 1, "
                        + "cancel_requested_at = COALESCE(cancel_requested_at, ?) "
                        + "WHERE id = ? AND state IN (?, ?)",
                AsyncInvocationStatus.CANCEL_REQUESTED.name(), cancelRequestedAt, id,
                AsyncInvocationStatus.LEASED.name(), AsyncInvocationStatus.RUNNING.name()) > 0;
    }

    @Override
    public boolean finalizeWithEpoch(AsyncInvocation invocation) {
        return database.execute("UPDATE " + TABLE + " SET state = ?, state_version = state_version + 1, "
                        + "owner_instance = NULL, lease_until = NULL, finished_at = ?, "
                        + "trace_id = COALESCE(?, trace_id), output = ?, output_file_id = ?, output_truncated = ?, "
                        + "error_code = ?, error_message = ?, retryable = ?, effects_may_have_occurred = ?, "
                        + "token_input = ?, token_output = ?, artifacts_json = ?::jsonb, dispatch_payload = NULL "
                        + "WHERE id = ? AND epoch = ? AND state IN (?, ?, ?)",
                invocation.state.name(),
                invocation.finishedAt,
                invocation.traceId,
                JsonSanitizer.text(invocation.output),
                invocation.outputFileId,
                Boolean.TRUE.equals(invocation.outputTruncated),
                invocation.errorCode,
                JsonSanitizer.text(invocation.errorMessage),
                invocation.retryable,
                Boolean.TRUE.equals(invocation.effectsMayHaveOccurred),
                invocation.tokenInput,
                invocation.tokenOutput,
                sanitizeJson(invocation.artifactsJson),
                invocation.id,
                invocation.epoch,
                AsyncInvocationStatus.LEASED.name(),
                AsyncInvocationStatus.RUNNING.name(),
                AsyncInvocationStatus.CANCEL_REQUESTED.name()) > 0;
    }

    @Override
    public boolean parkForApprovalWithEpoch(String id, long epoch, String traceId, ZonedDateTime updatedAt) {
        return database.execute("UPDATE " + TABLE + " SET state = ?, state_version = state_version + 1, "
                        + "owner_instance = NULL, lease_until = NULL, trace_id = COALESCE(?, trace_id) "
                        + "WHERE id = ? AND epoch = ? AND state IN (?, ?)",
                AsyncInvocationStatus.WAITING_APPROVAL.name(), traceId, id, epoch,
                AsyncInvocationStatus.LEASED.name(), AsyncInvocationStatus.RUNNING.name()) > 0;
    }

    @Override
    public boolean requeueFromWaitingApproval(String id, long pauseSeconds, ZonedDateTime now) {
        return database.execute("UPDATE " + TABLE + " SET state = ?, state_version = state_version + 1, "
                        + "owner_instance = NULL, lease_until = NULL, available_at = ?, "
                        + "deadline_at = CASE WHEN deadline_at IS NOT NULL THEN deadline_at + make_interval(secs => ?) ELSE NULL END "
                        + "WHERE id = ? AND state = ?",
                AsyncInvocationStatus.QUEUED.name(), now, pauseSeconds, id,
                AsyncInvocationStatus.WAITING_APPROVAL.name()) > 0;
    }

    @Override
    public boolean cancelWaitingApproval(String id, ZonedDateTime finishedAt) {
        return database.execute("UPDATE " + TABLE + " SET state = ?, state_version = state_version + 1, "
                        + "cancel_requested_at = COALESCE(cancel_requested_at, ?), finished_at = ?, "
                        + "error_code = ?, error_message = ?, retryable = ?, dispatch_payload = NULL "
                        + "WHERE id = ? AND state = ?",
                AsyncInvocationStatus.CANCELLED.name(), finishedAt, finishedAt,
                AsyncErrorCodes.CANCELLED, "cancelled while waiting for tool approval", Boolean.FALSE,
                id, AsyncInvocationStatus.WAITING_APPROVAL.name()) > 0;
    }

    @Override
    public boolean expireWaitingApproval(String id, String errorMessage, ZonedDateTime finishedAt) {
        return database.execute("UPDATE " + TABLE + " SET state = ?, state_version = state_version + 1, "
                        + "finished_at = ?, error_code = ?, error_message = ?, retryable = ?, dispatch_payload = NULL "
                        + "WHERE id = ? AND state = ?",
                AsyncInvocationStatus.TIMED_OUT.name(), finishedAt, AsyncErrorCodes.DEADLINE_EXCEEDED,
                JsonSanitizer.text(errorMessage), Boolean.FALSE, id,
                AsyncInvocationStatus.WAITING_APPROVAL.name()) > 0;
    }

    @Override
    public List<AsyncInvocation> findExpiredLeases(int limit) {
        return database.select(SELECT + " WHERE state IN (?, ?, ?) AND lease_until < now() "
                        + "ORDER BY lease_until ASC LIMIT ?",
                        PgAsyncInvocationRow.class,
                        AsyncInvocationStatus.LEASED.name(),
                        AsyncInvocationStatus.RUNNING.name(),
                        AsyncInvocationStatus.CANCEL_REQUESTED.name(),
                        limit)
                .stream().map(PgAsyncInvocationMapper::toDomain).toList();
    }

    @Override
    public boolean requeueExpiredLeased(String id, long epoch) {
        return database.execute("UPDATE " + TABLE + " SET state = ?, state_version = state_version + 1, "
                        + "owner_instance = NULL, lease_until = NULL, available_at = now() "
                        + "WHERE id = ? AND epoch = ? AND state = ? AND lease_until < now()",
                AsyncInvocationStatus.QUEUED.name(), id, epoch, AsyncInvocationStatus.LEASED.name()) > 0;
    }

    @Override
    public List<AsyncInvocation> findExpiredQueuedPastDeadline(int limit) {
        return database.select(SELECT + " WHERE state = ? AND deadline_at IS NOT NULL AND deadline_at <= now() "
                        + "ORDER BY deadline_at ASC LIMIT ?",
                        PgAsyncInvocationRow.class, AsyncInvocationStatus.QUEUED.name(), limit)
                .stream().map(PgAsyncInvocationMapper::toDomain).toList();
    }

    @Override
    public boolean expireQueuedDeadline(String id, ZonedDateTime finishedAt) {
        return database.execute("UPDATE " + TABLE + " SET state = ?, state_version = state_version + 1, "
                        + "finished_at = ?, error_code = ?, error_message = ?, retryable = ?, dispatch_payload = NULL "
                        + "WHERE id = ? AND state = ? AND deadline_at IS NOT NULL AND deadline_at <= now()",
                AsyncInvocationStatus.TIMED_OUT.name(), finishedAt, AsyncErrorCodes.DEADLINE_EXCEEDED,
                "invocation deadline exceeded while queued", Boolean.TRUE, id,
                AsyncInvocationStatus.QUEUED.name()) > 0;
    }
}
