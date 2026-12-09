package ai.core.server.async;

import core.framework.db.Database;
import core.framework.inject.Inject;

import java.util.List;

/**
 * PostgreSQL implementation of {@link AsyncKafkaPodStore}.
 *
 * @author xander
 */
public class PgAsyncKafkaPodStore implements AsyncKafkaPodStore {
    private static final String TABLE = "app.async_kafka_pod";

    private static AsyncKafkaPodStatus toDomain(PgAsyncKafkaPodRow row) {
        var status = new AsyncKafkaPodStatus();
        status.podInstance = row.podInstance;
        status.desiredRevision = row.desiredRevision != null ? row.desiredRevision : 0L;
        status.appliedRevision = row.appliedRevision != null ? row.appliedRevision : 0L;
        status.inboundPhase = row.inboundPhase;
        status.outboundPhase = row.outboundPhase;
        status.safeErrorCode = row.safeErrorCode;
        status.heartbeatAt = row.heartbeatAt;
        return status;
    }

    @Inject
    public Database database;

    @Override
    public void upsertHeartbeat(AsyncKafkaPodStatus status) {
        database.execute("INSERT INTO " + TABLE + " ("
                        + "pod_instance, desired_revision, applied_revision, inbound_phase, outbound_phase, safe_error_code, heartbeat_at"
                        + ") VALUES (?, ?, ?, ?, ?, ?, now()) "
                        + "ON CONFLICT (pod_instance) DO UPDATE SET desired_revision = EXCLUDED.desired_revision, "
                        + "applied_revision = EXCLUDED.applied_revision, inbound_phase = EXCLUDED.inbound_phase, "
                        + "outbound_phase = EXCLUDED.outbound_phase, safe_error_code = EXCLUDED.safe_error_code, "
                        + "heartbeat_at = now()",
                status.podInstance,
                status.desiredRevision != null ? status.desiredRevision : 0L,
                status.appliedRevision != null ? status.appliedRevision : 0L,
                status.inboundPhase,
                status.outboundPhase,
                status.safeErrorCode);
    }

    @Override
    public List<AsyncKafkaPodStatus> listActive(int activeWithinSeconds) {
        return database.select("SELECT pod_instance, desired_revision, applied_revision, inbound_phase, "
                        + "outbound_phase, safe_error_code, heartbeat_at FROM " + TABLE
                        + " WHERE heartbeat_at > now() - make_interval(secs => ?) ORDER BY pod_instance ASC",
                        PgAsyncKafkaPodRow.class, activeWithinSeconds)
                .stream().map(PgAsyncKafkaPodStore::toDomain).toList();
    }

    @Override
    public void delete(String podInstance) {
        database.execute("DELETE FROM " + TABLE + " WHERE pod_instance = ?", podInstance);
    }
}
