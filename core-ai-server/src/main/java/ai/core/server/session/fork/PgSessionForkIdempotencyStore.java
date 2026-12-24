package ai.core.server.session.fork;

import core.framework.db.Database;
import core.framework.inject.Inject;

import java.time.ZonedDateTime;
import java.util.Optional;

/**
 * PostgreSQL-backed idempotency store for session fork operations.
 *
 * @author xander
 */
public class PgSessionForkIdempotencyStore implements SessionForkIdempotencyStore {
    private static final String TABLE = "app.session_fork_idempotency";
    private static final String SELECT = "SELECT user_id, source_session_id, idempotency_key, request_hash, "
            + "child_session_id, response_json, created_at FROM " + TABLE;

    private static Record toRecord(PgSessionForkIdempotencyRow row) {
        return new Record(row.userId, row.sourceSessionId, row.idempotencyKey, row.requestHash,
                row.childSessionId, row.responseJson, row.createdAt);
    }

    @Inject
    Database database;

    @Override
    public Optional<Record> find(String userId, String sourceSessionId, String idempotencyKey) {
        return database.selectOne(
                SELECT + " WHERE user_id = ? AND source_session_id = ? AND idempotency_key = ?",
                PgSessionForkIdempotencyRow.class,
                userId, sourceSessionId, idempotencyKey
        ).map(PgSessionForkIdempotencyStore::toRecord);
    }

    @Override
    public boolean insertIfAbsent(Record record) {
        var createdAt = record.createdAt() != null ? record.createdAt() : ZonedDateTime.now();
        return database.execute(
                "INSERT INTO " + TABLE + " (user_id, source_session_id, idempotency_key, request_hash, "
                        + "child_session_id, response_json, created_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?) ON CONFLICT (user_id, source_session_id, idempotency_key) DO NOTHING",
                record.userId(), record.sourceSessionId(), record.idempotencyKey(), record.requestHash(),
                record.childSessionId(), record.responseJson(), createdAt
        ) > 0;
    }
}
