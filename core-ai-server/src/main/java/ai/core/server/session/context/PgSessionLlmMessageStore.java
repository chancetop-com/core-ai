package ai.core.server.session.context;

import ai.core.llm.domain.RoleType;
import ai.core.session.context.MessageSerializer;
import core.framework.db.Database;
import core.framework.inject.Inject;

import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * PostgreSQL store for {@code app.session_llm_messages}.
 *
 * @author xander
 */
public class PgSessionLlmMessageStore implements SessionLlmMessageStore {
    private static final String TABLE = "app.session_llm_messages";
    private static final String SELECT = "SELECT id, session_id, turn_id, seq, role, schema_version, "
            + "payload_json, blob_ref, inherited, created_at FROM " + TABLE;
    private static final int BATCH_CHUNK_SIZE = 100;

    private static SessionLlmMessageRecord toRecord(PgSessionLlmMessageRow row) {
        var record = new SessionLlmMessageRecord();
        record.id = row.id;
        record.sessionId = row.sessionId;
        record.turnId = row.turnId;
        record.seq = row.seq;
        record.role = RoleType.valueOf(row.role);
        record.schemaVersion = row.schemaVersion;
        record.payloadJson = row.payloadJson;
        record.blobRef = row.blobRef;
        record.inherited = row.inherited;
        record.createdAt = row.createdAt;
        return record;
    }

    @Inject
    Database database;

    @Override
    public void insert(SessionLlmMessageRecord record) {
        var createdAt = record.createdAt == null ? ZonedDateTime.now() : record.createdAt;
        int schemaVersion = record.schemaVersion == null ? SessionLlmMessageRecord.CURRENT_SCHEMA_VERSION : record.schemaVersion;
        database.execute("INSERT INTO " + TABLE + " (id, session_id, turn_id, seq, role, schema_version, "
                        + "payload_json, blob_ref, inherited, created_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                record.id, record.sessionId, record.turnId, record.seq, record.role.name(), schemaVersion,
                MessageSerializer.sanitizeNul(record.payloadJson), record.blobRef,
                Boolean.TRUE.equals(record.inherited), createdAt);
    }

    @Override
    public void insertBatch(List<SessionLlmMessageRecord> records) {
        if (records == null || records.isEmpty()) return;
        for (int start = 0; start < records.size(); start += BATCH_CHUNK_SIZE) {
            var chunk = records.subList(start, Math.min(start + BATCH_CHUNK_SIZE, records.size()));
            insertChunk(chunk);
        }
    }

    private void insertChunk(List<SessionLlmMessageRecord> chunk) {
        var sql = new StringBuilder(160 + chunk.size() * 32)
                .append("INSERT INTO ").append(TABLE)
                .append(" (id, session_id, turn_id, seq, role, schema_version, payload_json, blob_ref, inherited, created_at) VALUES ");
        var params = new ArrayList<>(chunk.size() * 10);
        for (int i = 0; i < chunk.size(); i++) {
            if (i > 0) sql.append(", ");
            sql.append("(?, ?, ?, ?, ?, ?, ?, ?, ?, ?)");
            var record = chunk.get(i);
            var createdAt = record.createdAt == null ? ZonedDateTime.now() : record.createdAt;
            int schemaVersion = record.schemaVersion == null ? SessionLlmMessageRecord.CURRENT_SCHEMA_VERSION : record.schemaVersion;
            params.add(record.id);
            params.add(record.sessionId);
            params.add(record.turnId);
            params.add(record.seq);
            params.add(record.role.name());
            params.add(schemaVersion);
            params.add(MessageSerializer.sanitizeNul(record.payloadJson));
            params.add(record.blobRef);
            params.add(Boolean.TRUE.equals(record.inherited));
            params.add(createdAt);
        }
        database.execute(sql.toString(), params.toArray());
    }

    @Override
    public long nextSeq(String sessionId) {
        return database.selectOne("SELECT CAST(COALESCE(max(seq), 0) + 1 AS BIGINT) AS val FROM " + TABLE + " WHERE session_id = ?",
                PgSessionLongRow.class, sessionId).map(row -> row.val).orElse(1L);
    }

    @Override
    public List<SessionLlmMessageRecord> listBySession(String sessionId) {
        return database.select(SELECT + " WHERE session_id = ? ORDER BY seq ASC",
                        PgSessionLlmMessageRow.class, sessionId)
                .stream().map(PgSessionLlmMessageStore::toRecord).toList();
    }

    @Override
    public void deleteBySession(String sessionId) {
        database.execute("DELETE FROM " + TABLE + " WHERE session_id = ?", sessionId);
    }
}
