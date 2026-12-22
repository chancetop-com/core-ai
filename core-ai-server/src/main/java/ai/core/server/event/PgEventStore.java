package ai.core.server.event;

import ai.core.event.EventEnvelope;
import ai.core.event.EventStore;
import ai.core.event.NewEvent;
import core.framework.db.Database;
import core.framework.inject.Inject;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * PostgreSQL implementation of {@link EventStore} backed by {@code app.event_log}.
 *
 * @author stephen
 */
public class PgEventStore implements EventStore {
    static final String TABLE = "app.event_log";
    static final String COLUMNS = "event_id, subject_type, subject_id, subject_seq, event_type, "
            + "dedupe_key, schema_version, payload::text AS payload, attributes::text AS attributes, "
            + "causal_depth, root_correlation_id, occurred_at, recorded_at";
    private static final String SELECT = "SELECT " + COLUMNS + " FROM " + TABLE;
    private static final String ADVISORY_LOCK_SQL = "SELECT CAST(1 AS BIGINT) AS seq FROM pg_advisory_xact_lock(hashtextextended(?, 0))";

    static EventEnvelope toEnvelope(PgEventLogRow row) {
        return new EventEnvelope(
                row.eventId,
                row.eventType,
                row.subjectType,
                row.subjectId,
                row.subjectSeq != null ? row.subjectSeq : 0L,
                row.dedupeKey,
                row.schemaVersion != null ? row.schemaVersion : 1,
                EventJsonCodec.toInstant(row.occurredAt),
                EventJsonCodec.fromPayloadJson(row.payload),
                EventJsonCodec.fromAttributesJson(row.attributes),
                row.causalDepth != null ? row.causalDepth : 0,
                row.rootCorrelationId);
    }

    @Inject
    public Database database;

    @Override
    public EventEnvelope append(NewEvent event) {
        acquireSubjectLock(event.subjectType(), event.subjectId());
        if (event.dedupeKey() != null) {
            var existing = findByDedupe(event.subjectType(), event.subjectId(), event.dedupeKey());
            if (existing.isPresent()) return existing.get();
        }
        long nextSeq = lastSeq(event.subjectType(), event.subjectId()) + 1L;
        var eventId = "evt_" + UUID.randomUUID();
        var occurredAt = event.occurredAt() != null ? event.occurredAt() : Instant.now();
        int inserted = database.execute(
                "INSERT INTO " + TABLE + " (event_id, subject_type, subject_id, subject_seq, event_type, "
                        + "dedupe_key, schema_version, payload, attributes, causal_depth, root_correlation_id, occurred_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?::jsonb, ?::jsonb, ?, ?, ?) "
                        + "ON CONFLICT (subject_type, subject_id, dedupe_key) WHERE dedupe_key IS NOT NULL DO NOTHING",
                eventId,
                event.subjectType(),
                event.subjectId(),
                nextSeq,
                event.type(),
                event.dedupeKey(),
                event.schemaVersion(),
                EventJsonCodec.toJson(event.payload()),
                EventJsonCodec.toJson(event.attributes()),
                event.causalDepth(),
                event.rootCorrelationId(),
                EventJsonCodec.toZdt(occurredAt));
        if (inserted == 0 && event.dedupeKey() != null) {
            return findByDedupe(event.subjectType(), event.subjectId(), event.dedupeKey())
                    .orElseThrow(() -> new IllegalStateException("deduped event missing after conflict, subject="
                            + event.subjectType() + ":" + event.subjectId() + ", dedupe=" + event.dedupeKey()));
        }
        return new EventEnvelope(
                eventId,
                event.type(),
                event.subjectType(),
                event.subjectId(),
                nextSeq,
                event.dedupeKey(),
                event.schemaVersion(),
                occurredAt,
                event.payload(),
                event.attributes(),
                event.causalDepth(),
                event.rootCorrelationId());
    }

    @Override
    public Optional<EventEnvelope> get(String eventId) {
        return database.selectOne(SELECT + " WHERE event_id = ?", PgEventLogRow.class, eventId)
                .map(PgEventStore::toEnvelope);
    }

    @Override
    public List<EventEnvelope> list(String subjectType, String subjectId, long afterSeq, int limit) {
        int effectiveLimit = limit <= 0 ? 100 : Math.min(limit, 500);
        return database.select(SELECT + " WHERE subject_type = ? AND subject_id = ? AND subject_seq > ? "
                        + "ORDER BY subject_seq ASC LIMIT ?",
                PgEventLogRow.class, subjectType, subjectId, afterSeq, effectiveLimit)
                .stream().map(PgEventStore::toEnvelope).toList();
    }

    @Override
    public long lastSeq(String subjectType, String subjectId) {
        return database.selectOne("SELECT COALESCE(MAX(subject_seq), 0) AS seq FROM " + TABLE
                        + " WHERE subject_type = ? AND subject_id = ?",
                PgEventSeqRow.class, subjectType, subjectId)
                .map(row -> row.seq != null ? row.seq : 0L)
                .orElse(0L);
    }

    public long lastSeqLocked(String subjectType, String subjectId) {
        try (var tx = database.beginTransaction()) {
            acquireSubjectLock(subjectType, subjectId);
            long seq = lastSeq(subjectType, subjectId);
            tx.commit();
            return seq;
        }
    }

    public int deleteRecordedBefore(Instant cutoff, int limit) {
        int effectiveLimit = limit <= 0 ? 1000 : limit;
        return database.execute("DELETE FROM " + TABLE + " WHERE event_id IN ("
                        + "SELECT e.event_id FROM " + TABLE + " e WHERE e.recorded_at < ? "
                        + "AND NOT EXISTS (SELECT 1 FROM app.event_deliveries d WHERE d.event_id = e.event_id) "
                        + "ORDER BY e.recorded_at ASC LIMIT ?)",
                EventJsonCodec.toZdt(cutoff), effectiveLimit);
    }

    private void acquireSubjectLock(String subjectType, String subjectId) {
        database.selectOne(ADVISORY_LOCK_SQL, PgEventSeqRow.class, subjectType + ":" + subjectId);
    }

    private Optional<EventEnvelope> findByDedupe(String subjectType, String subjectId, String dedupeKey) {
        return database.selectOne(SELECT + " WHERE subject_type = ? AND subject_id = ? AND dedupe_key = ?",
                PgEventLogRow.class, subjectType, subjectId, dedupeKey)
                .map(PgEventStore::toEnvelope);
    }
}
