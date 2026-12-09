package ai.core.server.async;

import core.framework.db.Column;

import java.time.ZonedDateTime;

/**
 * PostgreSQL row view for {@code app.async_kafka_pod}.
 *
 * @author xander
 */
public class PgAsyncKafkaPodRow {
    @Column(name = "pod_instance")
    public String podInstance;

    @Column(name = "desired_revision")
    public Long desiredRevision;

    @Column(name = "applied_revision")
    public Long appliedRevision;

    @Column(name = "inbound_phase")
    public String inboundPhase;

    @Column(name = "outbound_phase")
    public String outboundPhase;

    @Column(name = "safe_error_code")
    public String safeErrorCode;

    @Column(name = "heartbeat_at")
    public ZonedDateTime heartbeatAt;
}
