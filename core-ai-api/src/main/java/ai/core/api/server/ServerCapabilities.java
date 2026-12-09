package ai.core.api.server;

import core.framework.api.json.Property;

/**
 * Web-only capabilities response for GET /api/capabilities.
 * Deliberately decoupled from A2ACapabilities so web feature flags never leak
 * into the A2A agent card.
 */
public class ServerCapabilities {
    @Property(name = "chat")
    public Boolean chat;
    @Property(name = "traces")
    public Boolean traces;
    @Property(name = "prompts")
    public Boolean prompts;
    @Property(name = "dashboard")
    public Boolean dashboard;
    @Property(name = "plugins")
    public Boolean plugins;
    @Property(name = "dataset_reports")
    public Boolean datasetReports;
    @Property(name = "auth_required")
    public Boolean authRequired;
    @Property(name = "sandbox_terminal_enabled")
    public Boolean sandboxTerminalEnabled;
    @Property(name = "sandbox_terminal_gateway_url")
    public String sandboxTerminalGatewayUrl;
    @Property(name = "async_kafka")
    public AsyncKafkaCapabilities asyncKafka;

    public static class AsyncKafkaCapabilities {
        @Property(name = "enabled")
        public Boolean enabled;
        @Property(name = "inbound_enabled")
        public Boolean inboundEnabled;
        @Property(name = "outbound_enabled")
        public Boolean outboundEnabled;
        @Property(name = "request_topic")
        public String requestTopic;
        @Property(name = "result_topic")
        public String resultTopic;
    }
}
