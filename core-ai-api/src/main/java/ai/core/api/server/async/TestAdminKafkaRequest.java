package ai.core.api.server.async;

import core.framework.api.json.Property;

/**
 * Admin request to test unsaved or saved Kafka broker connectivity and topic metadata.
 *
 * @author xander
 */
public class TestAdminKafkaRequest {
    @Property(name = "bootstrap_servers")
    public String bootstrapServers;

    @Property(name = "security_protocol")
    public String securityProtocol;

    @Property(name = "sasl_mechanism")
    public String saslMechanism;

    @Property(name = "sasl_username")
    public String saslUsername;

    @Property(name = "sasl_password")
    public String saslPassword;

    @Property(name = "use_stored_password")
    public Boolean useStoredPassword;

    @Property(name = "request_topic")
    public String requestTopic;

    @Property(name = "result_topic")
    public String resultTopic;
}
