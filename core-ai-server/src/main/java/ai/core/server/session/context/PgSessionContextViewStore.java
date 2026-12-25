package ai.core.server.session.context;

import ai.core.session.context.MessageSerializer;
import core.framework.db.Database;
import core.framework.inject.Inject;

import java.time.ZonedDateTime;
import java.util.List;

/**
 * PostgreSQL store for {@code app.session_context_views}.
 *
 * @author xander
 */
public class PgSessionContextViewStore implements SessionContextViewStore {
    private static final String TABLE = "app.session_context_views";
    private static final String SELECT = "SELECT id, session_id, view_seq, after_turn_id, after_llm_seq, "
            + "view_type, synthetic_messages_json, kept_message_ids_json, invalidated_by_rewind, created_at FROM " + TABLE;

    private static SessionContextViewRecord toRecord(PgSessionContextViewRow row) {
        var record = new SessionContextViewRecord();
        record.id = row.id;
        record.sessionId = row.sessionId;
        record.viewSeq = row.viewSeq;
        record.afterTurnId = row.afterTurnId;
        record.afterLlmSeq = row.afterLlmSeq;
        record.viewType = row.viewType;
        record.syntheticMessagesJson = row.syntheticMessagesJson;
        record.keptMessageIdsJson = row.keptMessageIdsJson;
        record.invalidatedByRewind = row.invalidatedByRewind;
        record.createdAt = row.createdAt;
        return record;
    }

    @Inject
    Database database;

    @Override
    public void insert(SessionContextViewRecord record) {
        var createdAt = record.createdAt == null ? ZonedDateTime.now() : record.createdAt;
        database.execute("INSERT INTO " + TABLE + " (id, session_id, view_seq, after_turn_id, after_llm_seq, "
                        + "view_type, synthetic_messages_json, kept_message_ids_json, invalidated_by_rewind, created_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                record.id, record.sessionId, record.viewSeq, record.afterTurnId, record.afterLlmSeq,
                record.viewType, MessageSerializer.sanitizeNul(record.syntheticMessagesJson),
                MessageSerializer.sanitizeNul(record.keptMessageIdsJson),
                Boolean.TRUE.equals(record.invalidatedByRewind), createdAt);
    }

    @Override
    public long nextViewSeq(String sessionId) {
        return database.selectOne("SELECT CAST(COALESCE(max(view_seq), 0) + 1 AS BIGINT) AS val FROM " + TABLE + " WHERE session_id = ?",
                PgSessionLongRow.class, sessionId).map(row -> row.val).orElse(1L);
    }

    @Override
    public List<SessionContextViewRecord> listBySession(String sessionId) {
        return database.select(SELECT + " WHERE session_id = ? ORDER BY view_seq ASC",
                        PgSessionContextViewRow.class, sessionId)
                .stream().map(PgSessionContextViewStore::toRecord).toList();
    }

    @Override
    public void invalidateAfter(String sessionId, String afterTurnId, Long fromLlmSeq) {
        if (fromLlmSeq == null) {
            database.execute("UPDATE " + TABLE + " SET invalidated_by_rewind = TRUE "
                            + "WHERE session_id = ? AND after_turn_id = ? AND invalidated_by_rewind = FALSE",
                    sessionId, afterTurnId);
            return;
        }
        database.execute("UPDATE " + TABLE + " SET invalidated_by_rewind = TRUE "
                        + "WHERE session_id = ? AND (after_turn_id = ? OR after_llm_seq >= ?) AND invalidated_by_rewind = FALSE",
                sessionId, afterTurnId, fromLlmSeq);
    }

    @Override
    public void deleteBySession(String sessionId) {
        database.execute("DELETE FROM " + TABLE + " WHERE session_id = ?", sessionId);
    }
}
