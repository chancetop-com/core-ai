package ai.core.server.async;

/**
 * Store for the singleton Admin Kafka control configuration and audit log.
 *
 * @author xander
 */
public interface AsyncKafkaControlStore {
    AsyncKafkaControl get();

    boolean updateWithRevision(long expectedRevision, AsyncKafkaControl next, AuditEntry audit);

    void lockClusterIdIfUnset(String clusterId);

    record AuditEntry(String actorId, String changeKind, String safeDiffJson) {
    }
}
