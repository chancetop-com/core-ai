package ai.core.api.server.async;

import core.framework.api.json.Property;
import core.framework.api.validate.NotNull;

import java.time.ZonedDateTime;
import java.util.Map;

/**
 * Shared Kafka terminal or rejection event published to the global result topic.
 *
 * @author xander
 */
public class AsyncResultEventMessage {
    @NotNull
    @Property(name = "schema_version")
    public Integer schemaVersion;

    @NotNull
    @Property(name = "event_id")
    public String eventId;

    @NotNull
    @Property(name = "event_type")
    public String eventType;

    @NotNull
    @Property(name = "state_version")
    public Integer stateVersion;

    @NotNull
    @Property(name = "business_user_id")
    public String businessUserId;

    @NotNull
    @Property(name = "effective_user_id")
    public String effectiveUserId;

    @NotNull
    @Property(name = "invocation_id")
    public String invocationId;

    @Property(name = "run_id")
    public String runId;

    @NotNull
    @Property(name = "request_id")
    public String requestId;

    @NotNull
    @Property(name = "request_hash")
    public String requestHash;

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

    @Property(name = "result")
    public AsyncRunView.AsyncResultView result;

    @Property(name = "error")
    public AsyncRunView.AsyncErrorView error;

    @Property(name = "metadata")
    public Map<String, String> metadata;

    @NotNull
    @Property(name = "occurred_at")
    public ZonedDateTime occurredAt;
}
