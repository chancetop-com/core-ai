package ai.core.server.async;

import core.framework.db.Column;

import java.time.ZonedDateTime;

/**
 * PostgreSQL row view for {@code app.async_kafka_control}.
 *
 * @author xander
 */
public class PgAsyncKafkaControlRow {
    @Column(name = "revision")
    public Long revision;

    @Column(name = "enabled")
    public Boolean enabled;

    @Column(name = "inbound_enabled")
    public Boolean inboundEnabled;

    @Column(name = "outbound_enabled")
    public Boolean outboundEnabled;

    @Column(name = "cluster_id")
    public String clusterId;

    @Column(name = "bootstrap_servers")
    public String bootstrapServers;

    @Column(name = "security_protocol")
    public String securityProtocol;

    @Column(name = "sasl_mechanism")
    public String saslMechanism;

    @Column(name = "sasl_username")
    public String saslUsername;

    @Column(name = "sasl_password_enc")
    public String saslPasswordEnc;

    @Column(name = "request_topic")
    public String requestTopic;

    @Column(name = "result_topic")
    public String resultTopic;

    @Column(name = "consumer_group_id")
    public String consumerGroupId;

    @Column(name = "default_max_pending_per_biz")
    public Integer defaultMaxPendingPerBiz;

    @Column(name = "default_max_inflight_per_biz")
    public Integer defaultMaxInflightPerBiz;

    @Column(name = "updated_by")
    public String updatedBy;

    @Column(name = "updated_at")
    public ZonedDateTime updatedAt;
}
