package ai.core.api.server.session.sse;

import core.framework.api.json.Property;
import core.framework.api.validate.NotNull;

import java.time.ZonedDateTime;

/**
 * @author stephen
 */
public class SseToolApprovalRequestEvent extends SseBaseEvent {
    @NotNull
    @Property(name = "call_id")
    public String callId;

    @NotNull
    @Property(name = "tool_name")
    public String toolName;

    @Property(name = "arguments")
    public String arguments;

    @Property(name = "suggested_pattern")
    public String suggestedPattern;

    @Property(name = "approval_id")
    public String approvalId;

    @Property(name = "approval_page_url")
    public String approvalPageUrl;

    @Property(name = "args_sha256")
    public String argsSha256;

    @Property(name = "wait_expires_at")
    public ZonedDateTime waitExpiresAt;
}
