package ai.core.server.async;

import core.framework.db.Column;

import java.time.ZonedDateTime;

/**
 * PostgreSQL row view for {@code app.async_outbox}.
 *
 * @author xander
 */
public class PgAsyncOutboxRow {
    @Column(name = "event_id")
    public String eventId;

    @Column(name = "dedupe_key")
    public String dedupeKey;

    @Column(name = "invocation_id")
    public String invocationId;

    @Column(name = "business_user_id")
    public String businessUserId;

    @Column(name = "target_type")
    public String targetType;

    @Column(name = "target_id")
    public String targetId;

    @Column(name = "destination")
    public String destination;

    @Column(name = "partition_key")
    public String partitionKey;

    @Column(name = "event_type")
    public String eventType;

    @Column(name = "status_label")
    public String statusLabel;

    @Column(name = "payload_json")
    public String payloadJson;

    @Column(name = "state")
    public String state;

    @Column(name = "epoch")
    public Long epoch;

    @Column(name = "owner_instance")
    public String ownerInstance;

    @Column(name = "lease_until")
    public ZonedDateTime leaseUntil;

    @Column(name = "attempts")
    public Integer attempts;

    @Column(name = "available_at")
    public ZonedDateTime availableAt;

    @Column(name = "created_at")
    public ZonedDateTime createdAt;

    @Column(name = "sent_at")
    public ZonedDateTime sentAt;

    @Column(name = "broker_partition")
    public Integer brokerPartition;

    @Column(name = "broker_offset")
    public Long brokerOffset;

    @Column(name = "safe_error_code")
    public String safeErrorCode;
}
