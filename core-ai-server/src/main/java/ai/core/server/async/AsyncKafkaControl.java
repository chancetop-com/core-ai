package ai.core.server.async;

import java.time.ZonedDateTime;

/**
 * Global Admin-managed Kafka control configuration stored in {@code app.async_kafka_control}.
 *
 * @author xander
 */
public class AsyncKafkaControl {
    public static final int DEFAULT_MAX_PENDING_PER_BIZ = 200;
    public static final int DEFAULT_MAX_INFLIGHT_PER_BIZ = 10;
    public static final String DEFAULT_CONSUMER_GROUP_ID = "core-ai-server-async-v1";
    public static final String DEFAULT_SECURITY_PROTOCOL = "PLAINTEXT";

    public static AsyncKafkaControl defaults() {
        var control = new AsyncKafkaControl();
        control.revision = 0L;
        control.enabled = Boolean.FALSE;
        control.inboundEnabled = Boolean.FALSE;
        control.outboundEnabled = Boolean.TRUE;
        control.securityProtocol = DEFAULT_SECURITY_PROTOCOL;
        control.consumerGroupId = DEFAULT_CONSUMER_GROUP_ID;
        control.defaultMaxPendingPerBiz = DEFAULT_MAX_PENDING_PER_BIZ;
        control.defaultMaxInflightPerBiz = DEFAULT_MAX_INFLIGHT_PER_BIZ;
        return control;
    }

    public Long revision;
    public Boolean enabled;
    public Boolean inboundEnabled;
    public Boolean outboundEnabled;
    public String clusterId;
    public String bootstrapServers;
    public String securityProtocol;
    public String saslMechanism;
    public String saslUsername;
    public String saslPasswordEnc;
    public String requestTopic;
    public String resultTopic;
    public String consumerGroupId;
    public Integer defaultMaxPendingPerBiz;
    public Integer defaultMaxInflightPerBiz;
    public String updatedBy;
    public ZonedDateTime updatedAt;

    public boolean outboundReady() {
        return resultTopic != null
                && Boolean.TRUE.equals(enabled)
                && Boolean.TRUE.equals(outboundEnabled)
                && !resultTopic.isBlank();
    }

    public int maxPendingPerBiz() {
        return defaultMaxPendingPerBiz != null && defaultMaxPendingPerBiz > 0
                ? defaultMaxPendingPerBiz
                : DEFAULT_MAX_PENDING_PER_BIZ;
    }

    public int maxInflightPerBiz() {
        return defaultMaxInflightPerBiz != null && defaultMaxInflightPerBiz > 0
                ? defaultMaxInflightPerBiz
                : DEFAULT_MAX_INFLIGHT_PER_BIZ;
    }
}
