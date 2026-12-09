package ai.core.server.async;

import core.framework.db.Column;

import java.time.ZonedDateTime;

/**
 * PostgreSQL row view for {@code app.async_invocation}.
 *
 * @author xander
 */
public class PgAsyncInvocationRow {
    @Column(name = "id")
    public String id;

    @Column(name = "business_user_id")
    public String businessUserId;

    @Column(name = "effective_user_id")
    public String effectiveUserId;

    @Column(name = "source")
    public String source;

    @Column(name = "request_id")
    public String requestId;

    @Column(name = "request_hash")
    public String requestHash;

    @Column(name = "correlation_id")
    public String correlationId;

    @Column(name = "target_type")
    public String targetType;

    @Column(name = "target_id")
    public String targetId;

    @Column(name = "notify_mode")
    public String notifyMode;

    @Column(name = "result_topic")
    public String resultTopic;

    @Column(name = "run_id")
    public String runId;

    @Column(name = "trace_id")
    public String traceId;

    @Column(name = "state")
    public String state;

    @Column(name = "state_version")
    public Integer stateVersion;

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

    @Column(name = "deadline_at")
    public ZonedDateTime deadlineAt;

    @Column(name = "execution_started_at")
    public ZonedDateTime executionStartedAt;

    @Column(name = "cancel_requested_at")
    public ZonedDateTime cancelRequestedAt;

    @Column(name = "finished_at")
    public ZonedDateTime finishedAt;

    @Column(name = "output")
    public String output;

    @Column(name = "output_file_id")
    public String outputFileId;

    @Column(name = "output_truncated")
    public Boolean outputTruncated;

    @Column(name = "error_code")
    public String errorCode;

    @Column(name = "error_message")
    public String errorMessage;

    @Column(name = "retryable")
    public Boolean retryable;

    @Column(name = "effects_may_have_occurred")
    public Boolean effectsMayHaveOccurred;

    @Column(name = "token_input")
    public Long tokenInput;

    @Column(name = "token_output")
    public Long tokenOutput;

    @Column(name = "metadata_json")
    public String metadataJson;

    @Column(name = "artifacts_json")
    public String artifactsJson;

    @Column(name = "dispatch_payload")
    public String dispatchPayload;

    @Column(name = "created_at")
    public ZonedDateTime createdAt;

    @Column(name = "retain_until")
    public ZonedDateTime retainUntil;
}
