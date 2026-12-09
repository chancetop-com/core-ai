package ai.core.server.async;

import java.time.ZonedDateTime;

/**
 * Durable outbound notification event waiting to be published to Kafka.
 *
 * @author xander
 */
public class AsyncOutboxEvent {
    public String eventId;
    public String dedupeKey;
    public String invocationId;
    public String businessUserId;
    public String targetType;
    public String targetId;
    public String destination;
    public String partitionKey;
    public String eventType;
    public String statusLabel;
    public String payloadJson;
    public String state;
    public Long epoch;
    public String ownerInstance;
    public ZonedDateTime leaseUntil;
    public Integer attempts;
    public ZonedDateTime availableAt;
    public ZonedDateTime createdAt;
    public ZonedDateTime sentAt;
    public Integer brokerPartition;
    public Long brokerOffset;
    public String safeErrorCode;
}
