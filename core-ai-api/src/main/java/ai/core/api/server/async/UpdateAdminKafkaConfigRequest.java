package ai.core.api.server.async;

import core.framework.api.json.Property;
import core.framework.api.validate.NotNull;

/**
 * Admin request to update the global asynchronous Kafka configuration with optimistic locking.
 *
 * @author xander
 */
public class UpdateAdminKafkaConfigRequest {
    @NotNull
    @Property(name = "expected_revision")
    public Long expectedRevision;

    @NotNull
    @Property(name = "enabled")
    public Boolean enabled;

    @NotNull
    @Property(name = "inbound_enabled")
    public Boolean inboundEnabled;

    @NotNull
    @Property(name = "outbound_enabled")
    public Boolean outboundEnabled;

    @Property(name = "bootstrap_servers")
    public String bootstrapServers;

    @Property(name = "security_protocol")
    public String securityProtocol;

    @Property(name = "sasl_mechanism")
    public String saslMechanism;

    @Property(name = "sasl_username")
    public String saslUsername;

    @Property(name = "password_action")
    public AdminKafkaPasswordAction passwordAction;

    @Property(name = "sasl_password")
    public String saslPassword;

    @Property(name = "request_topic")
    public String requestTopic;

    @Property(name = "result_topic")
    public String resultTopic;

    @Property(name = "default_max_pending_per_biz")
    public Integer defaultMaxPendingPerBiz;

    @Property(name = "default_max_inflight_per_biz")
    public Integer defaultMaxInflightPerBiz;
}
