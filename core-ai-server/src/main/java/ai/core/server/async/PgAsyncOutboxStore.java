package ai.core.server.async;

import ai.core.server.util.JsonSanitizer;
import core.framework.db.Database;
import core.framework.inject.Inject;

import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;

/**
 * PostgreSQL implementation of {@link AsyncOutboxStore}.
 *
 * @author xander
 */
public class PgAsyncOutboxStore implements AsyncOutboxStore {
    private static final String TABLE = "app.async_outbox";
    private static final String COLUMNS = "event_id, dedupe_key, invocation_id, business_user_id, target_type, "
            + "target_id, destination, partition_key, event_type, status_label, payload_json::text AS payload_json, "
            + "state, epoch, owner_instance, lease_until, attempts, available_at, created_at, sent_at, "
            + "broker_partition, broker_offset, safe_error_code";
    private static final String SELECT = "SELECT " + COLUMNS + " FROM " + TABLE;
    private static final String SELECT_PENDING = SELECT
            + " WHERE state = ? AND available_at <= now() ORDER BY available_at ASC, created_at ASC LIMIT ? "
            + "FOR UPDATE SKIP LOCKED";

    private static AsyncOutboxEvent toDomain(PgAsyncOutboxRow row) {
        var event = new AsyncOutboxEvent();
        event.eventId = row.eventId;
        event.dedupeKey = row.dedupeKey;
        event.invocationId = row.invocationId;
        event.businessUserId = row.businessUserId;
        event.targetType = row.targetType;
        event.targetId = row.targetId;
        event.destination = row.destination;
        event.partitionKey = row.partitionKey;
        event.eventType = row.eventType;
        event.statusLabel = row.statusLabel;
        event.payloadJson = row.payloadJson;
        event.state = row.state;
        event.epoch = row.epoch;
        event.ownerInstance = row.ownerInstance;
        event.leaseUntil = row.leaseUntil;
        event.attempts = row.attempts;
        event.availableAt = row.availableAt;
        event.createdAt = row.createdAt;
        event.sentAt = row.sentAt;
        event.brokerPartition = row.brokerPartition;
        event.brokerOffset = row.brokerOffset;
        event.safeErrorCode = row.safeErrorCode;
        return event;
    }

    private static String sanitizeJson(String json) {
        return json == null ? null : JsonSanitizer.json(json);
    }

    @Inject
    public Database database;

    @Override
    public boolean insertIfAbsent(AsyncOutboxEvent event) {
        var now = event.createdAt != null ? event.createdAt : ZonedDateTime.now();
        var availableAt = event.availableAt != null ? event.availableAt : now;
        return database.execute("INSERT INTO " + TABLE + " ("
                        + "event_id, dedupe_key, invocation_id, business_user_id, target_type, target_id, "
                        + "destination, partition_key, event_type, status_label, payload_json, state, "
                        + "epoch, attempts, available_at, created_at"
                        + ") VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?::jsonb, ?, ?, ?, ?, ?) "
                        + "ON CONFLICT (dedupe_key) DO NOTHING",
                event.eventId,
                event.dedupeKey,
                event.invocationId,
                event.businessUserId,
                event.targetType,
                event.targetId,
                event.destination,
                event.partitionKey,
                event.eventType,
                event.statusLabel,
                sanitizeJson(event.payloadJson),
                event.state != null ? event.state : STATE_PENDING,
                event.epoch != null ? event.epoch : 0L,
                event.attempts != null ? event.attempts : 0,
                availableAt,
                now) > 0;
    }

    @Override
    public Optional<String> findLatestStateByInvocationId(String invocationId) {
        return database.selectOne("SELECT state AS value FROM " + TABLE
                        + " WHERE invocation_id = ? ORDER BY created_at DESC LIMIT 1",
                PgAsyncStringRow.class, invocationId).map(row -> row.value);
    }

    @Override
    public long countByState(String state) {
        return database.selectOne("SELECT count(*) AS total FROM " + TABLE + " WHERE state = ?",
                        PgAsyncCountRow.class, state)
                .map(row -> row.total != null ? row.total : 0L)
                .orElse(0L);
    }

    @Override
    public Optional<Long> oldestPendingAgeSeconds() {
        return database.selectOne("SELECT CAST(EXTRACT(EPOCH FROM (now() - min(created_at))) AS BIGINT) AS total "
                        + "FROM " + TABLE + " WHERE state = ?",
                        PgAsyncCountRow.class, STATE_PENDING)
                .map(row -> row.total)
                .map(age -> Math.max(0L, age));
    }

    @Override
    public List<AsyncOutboxEvent> listBlocked(int limit) {
        int effectiveLimit = limit <= 0 ? 50 : Math.min(limit, 200);
        return database.select(SELECT + " WHERE state = ? ORDER BY created_at DESC LIMIT ?",
                        PgAsyncOutboxRow.class, STATE_BLOCKED, effectiveLimit)
                .stream().map(PgAsyncOutboxStore::toDomain).toList();
    }

    @Override
    public int redriveByEventIds(List<String> eventIds) {
        if (eventIds == null || eventIds.isEmpty()) return 0;
        var placeholders = String.join(", ", Collections.nCopies(eventIds.size(), "?"));
        var params = new ArrayList<Object>(eventIds.size() + 2);
        params.add(STATE_PENDING);
        params.add(STATE_BLOCKED);
        params.addAll(eventIds);
        return database.execute("UPDATE " + TABLE + " SET state = ?, owner_instance = NULL, lease_until = NULL, "
                        + "available_at = now(), safe_error_code = NULL, attempts = 0 "
                        + "WHERE state = ? AND event_id IN (" + placeholders + ")",
                params.toArray());
    }

    @Override
    public int redriveBlockedBatch(int limit) {
        int effectiveLimit = limit <= 0 ? 100 : Math.min(limit, 500);
        return database.execute("UPDATE " + TABLE + " SET state = ?, owner_instance = NULL, lease_until = NULL, "
                        + "available_at = now(), safe_error_code = NULL, attempts = 0 "
                        + "WHERE event_id IN (SELECT event_id FROM " + TABLE
                        + " WHERE state = ? ORDER BY created_at ASC LIMIT ?)",
                STATE_PENDING, STATE_BLOCKED, effectiveLimit);
    }

    @Override
    public List<AsyncOutboxEvent> claimPending(String ownerInstance, int leaseSeconds, int limit) {
        var claimed = new ArrayList<AsyncOutboxEvent>();
        try (var transaction = database.beginTransaction()) {
            var rows = database.select(SELECT_PENDING, PgAsyncOutboxRow.class, STATE_PENDING, limit);
            for (var row : rows) {
                int updated = database.execute("UPDATE " + TABLE + " SET state = ?, epoch = epoch + 1, "
                                + "owner_instance = ?, lease_until = now() + make_interval(secs => ?), "
                                + "attempts = attempts + 1 WHERE event_id = ? AND state = ?",
                        STATE_SENDING, ownerInstance, leaseSeconds, row.eventId, STATE_PENDING);
                if (updated > 0) {
                    var event = toDomain(row);
                    event.state = STATE_SENDING;
                    event.epoch = (event.epoch != null ? event.epoch : 0L) + 1L;
                    event.attempts = (event.attempts != null ? event.attempts : 0) + 1;
                    event.ownerInstance = ownerInstance;
                    claimed.add(event);
                }
            }
            transaction.commit();
        }
        return claimed;
    }

    @Override
    public boolean markSent(String eventId, long epoch, int brokerPartition, long brokerOffset, ZonedDateTime sentAt) {
        return database.execute("UPDATE " + TABLE + " SET state = ?, owner_instance = NULL, lease_until = NULL, "
                        + "sent_at = ?, broker_partition = ?, broker_offset = ?, safe_error_code = NULL "
                        + "WHERE event_id = ? AND epoch = ? AND state = ?",
                STATE_SENT, sentAt, brokerPartition, brokerOffset, eventId, epoch, STATE_SENDING) > 0;
    }

    @Override
    public boolean markRetry(String eventId, long epoch, int delaySeconds, String safeErrorCode) {
        return database.execute("UPDATE " + TABLE + " SET state = ?, owner_instance = NULL, lease_until = NULL, "
                        + "available_at = now() + make_interval(secs => ?), safe_error_code = ? "
                        + "WHERE event_id = ? AND epoch = ? AND state = ?",
                STATE_PENDING, Math.max(1, delaySeconds), safeErrorCode, eventId, epoch, STATE_SENDING) > 0;
    }

    @Override
    public boolean markBlocked(String eventId, long epoch, String safeErrorCode) {
        return database.execute("UPDATE " + TABLE + " SET state = ?, owner_instance = NULL, lease_until = NULL, "
                        + "safe_error_code = ? WHERE event_id = ? AND epoch = ? AND state = ?",
                STATE_BLOCKED, safeErrorCode, eventId, epoch, STATE_SENDING) > 0;
    }

    @Override
    public int requeueExpiredSending(int limit) {
        return database.execute("UPDATE " + TABLE + " SET state = ?, owner_instance = NULL, lease_until = NULL, "
                        + "available_at = now() WHERE event_id IN (SELECT event_id FROM " + TABLE
                        + " WHERE state = ? AND lease_until < now() ORDER BY lease_until ASC LIMIT ?)",
                STATE_PENDING, STATE_SENDING, limit);
    }
}
