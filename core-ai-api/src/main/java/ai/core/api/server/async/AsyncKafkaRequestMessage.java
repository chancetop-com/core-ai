package ai.core.api.server.async;

import core.framework.api.json.Property;
import core.framework.api.validate.NotNull;

import java.time.ZonedDateTime;
import java.util.List;
import java.util.Map;

/**
 * Shared Kafka request DTO published by internal backend services to the global request topic.
 *
 * @author xander
 */
public class AsyncKafkaRequestMessage {
    @NotNull
    @Property(name = "schema_version")
    public Integer schemaVersion;

    @Property(name = "command")
    public AsyncKafkaCommand command;

    @NotNull
    @Property(name = "business_user_id")
    public String businessUserId;

    @Property(name = "sub_user_id")
    public String subUserId;

    @NotNull
    @Property(name = "request_id")
    public String requestId;

    @Property(name = "correlation_id")
    public String correlationId;

    @Property(name = "target_type")
    public AsyncTargetType targetType;

    @Property(name = "target_id")
    public String targetId;

    @Property(name = "input")
    public String input;

    @Property(name = "attachments")
    public List<AsyncAttachmentRef> attachments;

    @Property(name = "timeout_seconds")
    public Integer timeoutSeconds;

    @Property(name = "deadline_at")
    public ZonedDateTime deadlineAt;

    @Property(name = "metadata")
    public Map<String, String> metadata;
}
