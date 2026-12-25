package ai.core.api.server.session;

import core.framework.api.json.Property;
import core.framework.api.validate.NotNull;

import java.time.ZonedDateTime;

/**
 * @author stephen
 */
public class ToolApprovalRequestEvent implements AgentEvent {
    public static ToolApprovalRequestEvent of(String sessionId, String callId, String toolName, String arguments, String suggestedPattern) {
        var event = new ToolApprovalRequestEvent();
        event.sessionId = sessionId;
        event.callId = callId;
        event.toolName = toolName;
        event.arguments = arguments;
        event.suggestedPattern = suggestedPattern;
        return event;
    }

    @NotNull
    @Property(name = "sessionId")
    public String sessionId;

    @NotNull
    @Property(name = "callId")
    public String callId;

    @NotNull
    @Property(name = "toolName")
    public String toolName;

    @Property(name = "arguments")
    public String arguments;

    @Property(name = "suggestedPattern")
    public String suggestedPattern;

    @Property(name = "approval_id")
    public String approvalId;

    @Property(name = "approval_page_url")
    public String approvalPageUrl;

    @Property(name = "args_sha256")
    public String argsSha256;

    @Property(name = "wait_expires_at")
    public ZonedDateTime waitExpiresAt;

    public ToolApprovalRequestEvent withApprovalMetadata(String approvalId, String approvalPageUrl,
                                                         String argsSha256, ZonedDateTime waitExpiresAt) {
        this.approvalId = approvalId;
        this.approvalPageUrl = approvalPageUrl;
        this.argsSha256 = argsSha256;
        this.waitExpiresAt = waitExpiresAt;
        return this;
    }

    @Override
    public String sessionId() {
        return sessionId;
    }
}
