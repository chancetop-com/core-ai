package ai.core.server.async;

import java.time.ZonedDateTime;

/**
 * Per-pod Kafka runtime status heartbeat stored in {@code app.async_kafka_pod}.
 *
 * @author xander
 */
public class AsyncKafkaPodStatus {
    public String podInstance;
    public Long desiredRevision;
    public Long appliedRevision;
    public String inboundPhase;
    public String outboundPhase;
    public String safeErrorCode;
    public ZonedDateTime heartbeatAt;
}
