package ai.core.server.session.context;

import ai.core.session.context.SessionContextTurn;
import core.framework.db.Database;
import core.framework.inject.Inject;

import java.time.ZonedDateTime;
import java.util.List;
import java.util.Optional;

/**
 * PostgreSQL store for {@code app.session_turns}.
 *
 * @author xander
 */
public class PgSessionTurnStore implements SessionTurnStore {
    private static final String TABLE = "app.session_turns";
    private static final String SELECT = "SELECT id, session_id, turn_seq, status, display_user_seqs_json, "
            + "display_agent_seq, first_llm_seq, last_llm_seq, rewound, is_legacy_baseline, "
            + "created_at, completed_at FROM " + TABLE;

    private static SessionTurnRecord toRecord(PgSessionTurnRow row) {
        var record = new SessionTurnRecord();
        record.id = row.id;
        record.sessionId = row.sessionId;
        record.turnSeq = row.turnSeq;
        record.status = row.status;
        record.displayUserSeqsJson = row.displayUserSeqsJson;
        record.displayAgentSeq = row.displayAgentSeq;
        record.firstLlmSeq = row.firstLlmSeq;
        record.lastLlmSeq = row.lastLlmSeq;
        record.rewound = row.rewound;
        record.isLegacyBaseline = row.isLegacyBaseline;
        record.createdAt = row.createdAt;
        record.completedAt = row.completedAt;
        return record;
    }

    @Inject
    Database database;

    @Override
    public void insert(SessionTurnRecord turn) {
        var createdAt = turn.createdAt == null ? ZonedDateTime.now() : turn.createdAt;
        database.execute("INSERT INTO " + TABLE + " (id, session_id, turn_seq, status, display_user_seqs_json, "
                        + "display_agent_seq, first_llm_seq, last_llm_seq, rewound, is_legacy_baseline, "
                        + "created_at, completed_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                turn.id, turn.sessionId, turn.turnSeq, turn.status, turn.displayUserSeqsJson,
                turn.displayAgentSeq, turn.firstLlmSeq, turn.lastLlmSeq,
                Boolean.TRUE.equals(turn.rewound), Boolean.TRUE.equals(turn.isLegacyBaseline),
                createdAt, turn.completedAt);
    }

    @Override
    public void markCompleted(String sessionId, String turnId, TurnCompletion completion) {
        var effectiveCompletedAt = completion.completedAt() == null ? ZonedDateTime.now() : completion.completedAt();
        database.execute("UPDATE " + TABLE + " SET status = ?, display_user_seqs_json = ?, display_agent_seq = ?, "
                        + "first_llm_seq = COALESCE(first_llm_seq, ?), last_llm_seq = ?, completed_at = ? "
                        + "WHERE session_id = ? AND id = ?",
                SessionContextTurn.STATUS_COMPLETED, completion.displayUserSeqsJson(), completion.displayAgentSeq(),
                completion.firstLlmSeq(), completion.lastLlmSeq(), effectiveCompletedAt, sessionId, turnId);
    }

    @Override
    public void markTerminal(String sessionId, String turnId, String status, ZonedDateTime completedAt) {
        var effectiveCompletedAt = completedAt == null ? ZonedDateTime.now() : completedAt;
        database.execute("UPDATE " + TABLE + " SET status = ?, completed_at = ? WHERE session_id = ? AND id = ?",
                status, effectiveCompletedAt, sessionId, turnId);
    }

    @Override
    public void markRewound(String sessionId, String turnId) {
        database.execute("UPDATE " + TABLE + " SET rewound = TRUE WHERE session_id = ? AND id = ?",
                sessionId, turnId);
    }

    @Override
    public long nextTurnSeq(String sessionId) {
        return database.selectOne("SELECT CAST(COALESCE(max(turn_seq), 0) + 1 AS BIGINT) AS val FROM " + TABLE + " WHERE session_id = ?",
                PgSessionLongRow.class, sessionId).map(row -> row.val).orElse(1L);
    }

    @Override
    public List<SessionTurnRecord> listBySession(String sessionId) {
        return database.select(SELECT + " WHERE session_id = ? ORDER BY turn_seq ASC",
                        PgSessionTurnRow.class, sessionId)
                .stream().map(PgSessionTurnStore::toRecord).toList();
    }

    @Override
    public Optional<SessionTurnRecord> findByDisplayAgentSeq(String sessionId, long displayAgentSeq) {
        return database.selectOne(SELECT + " WHERE session_id = ? AND display_agent_seq = ?",
                        PgSessionTurnRow.class, sessionId, displayAgentSeq)
                .map(PgSessionTurnStore::toRecord);
    }

    @Override
    public boolean hasAnyTurns(String sessionId) {
        return database.selectOne("SELECT CAST(1 AS BIGINT) AS val FROM " + TABLE + " WHERE session_id = ? LIMIT 1",
                PgSessionLongRow.class, sessionId).isPresent();
    }

    @Override
    public void deleteBySession(String sessionId) {
        database.execute("DELETE FROM " + TABLE + " WHERE session_id = ?", sessionId);
    }

    @Override
    public void runInTransaction(Runnable work) {
        try (var transaction = database.beginTransaction()) {
            work.run();
            transaction.commit();
        }
    }
}
