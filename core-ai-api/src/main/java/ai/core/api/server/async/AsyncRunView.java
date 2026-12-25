package ai.core.api.server.async;

import ai.core.api.server.approval.PendingApprovalView;
import core.framework.api.json.Property;
import core.framework.api.validate.NotNull;

import java.time.ZonedDateTime;
import java.util.List;
import java.util.Map;

/**
 * Authoritative view of an asynchronous invocation returned by HTTP lookup and cancel endpoints.
 *
 * @author xander
 */
public class AsyncRunView {
    @NotNull
    @Property(name = "schema_version")
    public Integer schemaVersion;

    @NotNull
    @Property(name = "invocation_id")
    public String invocationId;

    @NotNull
    @Property(name = "request_id")
    public String requestId;

    @Property(name = "run_id")
    public String runId;

    @Property(name = "correlation_id")
    public String correlationId;

    @NotNull
    @Property(name = "target_type")
    public AsyncTargetType targetType;

    @NotNull
    @Property(name = "target_id")
    public String targetId;

    @NotNull
    @Property(name = "status")
    public AsyncInvocationStatus status;

    @NotNull
    @Property(name = "state_version")
    public Integer stateVersion;

    @NotNull
    @Property(name = "notification_status")
    public AsyncNotificationStatus notificationStatus;

    @Property(name = "trace_id")
    public String traceId;

    @Property(name = "result")
    public AsyncResultView result;

    @Property(name = "error")
    public AsyncErrorView error;

    @Property(name = "metadata")
    public Map<String, String> metadata;

    @NotNull
    @Property(name = "created_at")
    public ZonedDateTime createdAt;

    @Property(name = "started_at")
    public ZonedDateTime startedAt;

    @Property(name = "finished_at")
    public ZonedDateTime finishedAt;

    @Property(name = "pending_approval")
    public PendingApprovalView pendingApproval;

    public static class AsyncResultView {
        @Property(name = "output")
        public String output;

        @NotNull
        @Property(name = "output_truncated")
        public Boolean outputTruncated;

        @Property(name = "output_file_id")
        public String outputFileId;

        @Property(name = "artifacts")
        public List<AsyncArtifactRef> artifacts;

        @Property(name = "usage")
        public TokenUsageView usage;
    }

    public static class AsyncArtifactRef {
        @NotNull
        @Property(name = "file_id")
        public String fileId;

        @Property(name = "file_name")
        public String fileName;

        @Property(name = "content_type")
        public String contentType;

        @Property(name = "size")
        public Long size;

        @Property(name = "title")
        public String title;
    }

    public static class TokenUsageView {
        @Property(name = "input_tokens")
        public Long inputTokens;

        @Property(name = "output_tokens")
        public Long outputTokens;
    }

    public static class AsyncErrorView {
        @NotNull
        @Property(name = "code")
        public String code;

        @NotNull
        @Property(name = "message")
        public String message;

        @NotNull
        @Property(name = "retryable")
        public Boolean retryable;

        @Property(name = "retry_after_seconds")
        public Integer retryAfterSeconds;

        @NotNull
        @Property(name = "effects_may_have_occurred")
        public Boolean effectsMayHaveOccurred;
    }
}
