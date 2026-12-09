package ai.core.server.async;

import java.time.ZonedDateTime;

/**
 * Physical Kafka record deduplication and quarantine entry stored in {@code app.async_inbox}.
 *
 * @author xander
 */
public class AsyncInboxRecord {
    public String clusterId;
    public String topicName;
    public Integer partitionNo;
    public Long recordOffset;
    public String businessUserId;
    public String requestId;
    public String disposition;
    public String safeErrorCode;
    public String payloadHash;
    public String payloadPreview;
    public ZonedDateTime recordedAt;
}
