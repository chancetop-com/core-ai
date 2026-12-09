package ai.core.server.async;

import ai.core.server.util.JsonSanitizer;
import core.framework.db.Database;
import core.framework.inject.Inject;

/**
 * PostgreSQL implementation of {@link AsyncKafkaControlStore}.
 *
 * @author xander
 */
public class PgAsyncKafkaControlStore implements AsyncKafkaControlStore {
    private static final String TABLE = "app.async_kafka_control";
    private static final String AUDIT_TABLE = "app.async_config_audit";
    private static final String SELECT = "SELECT revision, enabled, inbound_enabled, outbound_enabled, cluster_id, "
            + "bootstrap_servers, security_protocol, sasl_mechanism, sasl_username, sasl_password_enc, "
            + "request_topic, result_topic, consumer_group_id, default_max_pending_per_biz, "
            + "default_max_inflight_per_biz, updated_by, updated_at FROM " + TABLE + " WHERE singleton = ?";

    private static AsyncKafkaControl toDomain(PgAsyncKafkaControlRow row) {
        var control = new AsyncKafkaControl();
        control.revision = row.revision != null ? row.revision : 0L;
        control.enabled = Boolean.TRUE.equals(row.enabled);
        control.inboundEnabled = Boolean.TRUE.equals(row.inboundEnabled);
        control.outboundEnabled = row.outboundEnabled == null || Boolean.TRUE.equals(row.outboundEnabled);
        control.clusterId = row.clusterId;
        control.bootstrapServers = row.bootstrapServers;
        control.securityProtocol = row.securityProtocol != null ? row.securityProtocol : AsyncKafkaControl.DEFAULT_SECURITY_PROTOCOL;
        control.saslMechanism = row.saslMechanism;
        control.saslUsername = row.saslUsername;
        control.saslPasswordEnc = row.saslPasswordEnc;
        control.requestTopic = row.requestTopic;
        control.resultTopic = row.resultTopic;
        control.consumerGroupId = row.consumerGroupId != null ? row.consumerGroupId : AsyncKafkaControl.DEFAULT_CONSUMER_GROUP_ID;
        control.defaultMaxPendingPerBiz = row.defaultMaxPendingPerBiz != null
                ? row.defaultMaxPendingPerBiz
                : AsyncKafkaControl.DEFAULT_MAX_PENDING_PER_BIZ;
        control.defaultMaxInflightPerBiz = row.defaultMaxInflightPerBiz != null
                ? row.defaultMaxInflightPerBiz
                : AsyncKafkaControl.DEFAULT_MAX_INFLIGHT_PER_BIZ;
        control.updatedBy = row.updatedBy;
        control.updatedAt = row.updatedAt;
        return control;
    }

    @Inject
    public Database database;

    @Override
    public AsyncKafkaControl get() {
        return database.selectOne(SELECT, PgAsyncKafkaControlRow.class, 1)
                .map(PgAsyncKafkaControlStore::toDomain)
                .orElseGet(AsyncKafkaControl::defaults);
    }

    @Override
    public boolean updateWithRevision(long expectedRevision, AsyncKafkaControl next, AuditEntry audit) {
        long nextRevision = expectedRevision + 1;
        try (var transaction = database.beginTransaction()) {
            int updated = database.execute("UPDATE " + TABLE + " SET revision = ?, enabled = ?, inbound_enabled = ?, "
                            + "outbound_enabled = ?, cluster_id = ?, bootstrap_servers = ?, security_protocol = ?, "
                            + "sasl_mechanism = ?, sasl_username = ?, sasl_password_enc = ?, request_topic = ?, "
                            + "result_topic = ?, default_max_pending_per_biz = ?, default_max_inflight_per_biz = ?, "
                            + "updated_by = ?, updated_at = now() WHERE singleton = ? AND revision = ?",
                    nextRevision,
                    Boolean.TRUE.equals(next.enabled),
                    Boolean.TRUE.equals(next.inboundEnabled),
                    Boolean.TRUE.equals(next.outboundEnabled),
                    next.clusterId,
                    next.bootstrapServers,
                    next.securityProtocol,
                    next.saslMechanism,
                    next.saslUsername,
                    next.saslPasswordEnc,
                    next.requestTopic,
                    next.resultTopic,
                    next.maxPendingPerBiz(),
                    next.maxInflightPerBiz(),
                    audit.actorId(),
                    1,
                    expectedRevision);
            if (updated == 0) {
                transaction.rollback();
                return false;
            }
            var safeDiff = audit.safeDiffJson() != null ? JsonSanitizer.json(audit.safeDiffJson()) : "{}";
            database.execute("INSERT INTO " + AUDIT_TABLE + " (revision, actor_id, change_kind, safe_diff, changed_at) "
                            + "VALUES (?, ?, ?, ?::jsonb, now())",
                    nextRevision, audit.actorId(), audit.changeKind(), safeDiff);
            transaction.commit();
            return true;
        }
    }

    @Override
    public void lockClusterIdIfUnset(String clusterId) {
        if (clusterId == null || clusterId.isBlank()) return;
        database.execute("UPDATE " + TABLE + " SET cluster_id = ? WHERE singleton = ? "
                        + "AND (cluster_id IS NULL OR cluster_id = ?)",
                clusterId, 1, "");
    }
}
