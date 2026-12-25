package ai.core.api.server.async;

import core.framework.api.json.Property;
import core.framework.api.validate.NotNull;

import java.time.ZonedDateTime;
import java.util.List;
import java.util.Map;

/**
 * HTTP submission payload for {@code POST /api/async/v1/runs}.
 *
 * @author xander
 */
public class AsyncInvocationRequest {
    @Property(name = "schema_version")
    public Integer schemaVersion;

    @Property(name = "request_id")
    public String requestId;

    @Property(name = "correlation_id")
    public String correlationId;

    @NotNull
    @Property(name = "target_type")
    public AsyncTargetType targetType;

    @Property(name = "target_id")
    public String targetId;

    @Property(name = "target_name")
    public String targetName;

    @Property(name = "input")
    public String input;

    @Property(name = "attachments")
    public List<AsyncAttachmentRef> attachments;

    @Property(name = "notify_mode")
    public AsyncNotifyMode notifyMode;

    @Property(name = "timeout_seconds")
    public Integer timeoutSeconds;

    @Property(name = "deadline_at")
    public ZonedDateTime deadlineAt;

    @Property(name = "metadata")
    public Map<String, String> metadata;
}
