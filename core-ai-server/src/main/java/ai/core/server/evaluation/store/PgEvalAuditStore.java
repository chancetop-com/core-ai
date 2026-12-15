package ai.core.server.evaluation.store;

import core.framework.db.Database;
import core.framework.inject.Inject;

import java.time.ZonedDateTime;
import java.util.UUID;

/**
 * @author stephen
 */
public class PgEvalAuditStore implements EvalAuditStore {
    private static final int MAX_DETAIL_LENGTH = 2000;

    @Inject
    public Database database;

    @Override
    public void record(String evaluationId, String runId, String actorId, String eventType, String detail) {
        database.execute("INSERT INTO app.eval_audit_events (id, evaluation_id, run_id, actor_id, event_type, detail, created_at) "
                + "VALUES (?, ?, ?, ?, ?, ?, ?)",
            UUID.randomUUID().toString(), evaluationId, runId, actorId, eventType, truncate(detail), ZonedDateTime.now());
    }

    private String truncate(String value) {
        if (value == null || value.length() <= MAX_DETAIL_LENGTH) return value;
        return value.substring(0, MAX_DETAIL_LENGTH);
    }
}
