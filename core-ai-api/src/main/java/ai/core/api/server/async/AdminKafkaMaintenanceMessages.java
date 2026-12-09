package ai.core.api.server.async;

import core.framework.api.json.Property;
import core.framework.api.validate.NotNull;
import core.framework.api.web.service.QueryParam;

import java.time.ZonedDateTime;
import java.util.List;

/**
 * Admin requests and responses for redriving blocked outbox notifications and inspecting
 * quarantined Kafka inbox records.
 *
 * @author xander
 */
public final class AdminKafkaMaintenanceMessages {
    private AdminKafkaMaintenanceMessages() {
    }

    public static class LimitQueryRequest {
        @QueryParam(name = "limit")
        public Integer limit;
    }

    public static class RedriveOutboxRequest {
        @Property(name = "event_ids")
        public List<String> eventIds;

        @Property(name = "limit")
        public Integer limit;
    }

    public static class RedriveOutboxResponse {
        @NotNull
        @Property(name = "redriven_count")
        public Integer redrivenCount;
    }

    public static class ListBlockedOutboxResponse {
        @NotNull
        @Property(name = "items")
        public List<BlockedOutboxItem> items;

        @NotNull
        @Property(name = "total")
        public Long total;
    }

    public static class BlockedOutboxItem {
        @NotNull
        @Property(name = "event_id")
        public String eventId;

        @NotNull
        @Property(name = "invocation_id")
        public String invocationId;

        @NotNull
        @Property(name = "business_user_id")
        public String businessUserId;

        @NotNull
        @Property(name = "target_type")
        public String targetType;

        @NotNull
        @Property(name = "target_id")
        public String targetId;

        @NotNull
        @Property(name = "destination")
        public String destination;

        @NotNull
        @Property(name = "event_type")
        public String eventType;

        @NotNull
        @Property(name = "status_label")
        public String statusLabel;

        @NotNull
        @Property(name = "attempts")
        public Integer attempts;

        @Property(name = "safe_error_code")
        public String safeErrorCode;

        @Property(name = "created_at")
        public ZonedDateTime createdAt;
    }

    public static class ListQuarantinedInboxResponse {
        @NotNull
        @Property(name = "items")
        public List<QuarantinedInboxItem> items;

        @NotNull
        @Property(name = "total")
        public Long total;
    }

    public static class QuarantinedInboxItem {
        @NotNull
        @Property(name = "cluster_id")
        public String clusterId;

        @NotNull
        @Property(name = "topic_name")
        public String topicName;

        @NotNull
        @Property(name = "partition_no")
        public Integer partitionNo;

        @NotNull
        @Property(name = "record_offset")
        public Long recordOffset;

        @Property(name = "business_user_id")
        public String businessUserId;

        @Property(name = "request_id")
        public String requestId;

        @Property(name = "safe_error_code")
        public String safeErrorCode;

        @Property(name = "payload_hash")
        public String payloadHash;

        @Property(name = "payload_preview")
        public String payloadPreview;

        @Property(name = "recorded_at")
        public ZonedDateTime recordedAt;
    }
}
