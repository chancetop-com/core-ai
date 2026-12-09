package ai.core.server.async;

import core.framework.db.Column;

import java.time.ZonedDateTime;

/**
 * PostgreSQL row view for {@code app.async_inbox}.
 *
 * @author xander
 */
public class PgAsyncInboxRow {
    @Column(name = "cluster_id")
    public String clusterId;

    @Column(name = "topic_name")
    public String topicName;

    @Column(name = "partition_no")
    public Integer partitionNo;

    @Column(name = "record_offset")
    public Long recordOffset;

    @Column(name = "business_user_id")
    public String businessUserId;

    @Column(name = "request_id")
    public String requestId;

    @Column(name = "disposition")
    public String disposition;

    @Column(name = "safe_error_code")
    public String safeErrorCode;

    @Column(name = "payload_hash")
    public String payloadHash;

    @Column(name = "payload_preview")
    public String payloadPreview;

    @Column(name = "recorded_at")
    public ZonedDateTime recordedAt;
}
