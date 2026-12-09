package ai.core.api.server.async;

import core.framework.api.json.Property;
import core.framework.api.validate.NotNull;

import java.time.ZonedDateTime;

/**
 * Admin view of the global asynchronous Kafka control configuration without exposing password material.
 *
 * @author xander
 */
public class AdminKafkaConfigView {
    @NotNull
    @Property(name = "revision")
    public Long revision;

    @NotNull
    @Property(name = "enabled")
    public Boolean enabled;

    @NotNull
    @Property(name = "inbound_enabled")
    public Boolean inboundEnabled;

    @NotNull
    @Property(name = "outbound_enabled")
    public Boolean outboundEnabled;

    @Property(name = "cluster_id")
    public String clusterId;

    @Property(name = "bootstrap_servers")
    public String bootstrapServers;

    @NotNull
    @Property(name = "security_protocol")
    public String securityProtocol;

    @Property(name = "sasl_mechanism")
    public String saslMechanism;

    @Property(name = "sasl_username")
    public String saslUsername;

    @NotNull
    @Property(name = "has_sasl_password")
    public Boolean hasSaslPassword;

    @Property(name = "request_topic")
    public String requestTopic;

    @Property(name = "result_topic")
    public String resultTopic;

    @NotNull
    @Property(name = "consumer_group_id")
    public String consumerGroupId;

    @NotNull
    @Property(name = "default_max_pending_per_biz")
    public Integer defaultMaxPendingPerBiz;

    @NotNull
    @Property(name = "default_max_inflight_per_biz")
    public Integer defaultMaxInflightPerBiz;

    @Property(name = "updated_by")
    public String updatedBy;

    @Property(name = "updated_at")
    public ZonedDateTime updatedAt;
}
