package ai.core.api.server.session;

import core.framework.api.json.Property;
import core.framework.api.validate.NotNull;

/**
 * An approval request stopped waiting: it was answered, it timed out, or the agent that asked was
 * cancelled. A denied call never produces a tool result, so this is what tells a client to put the
 * request away.
 *
 * @author xander
 */
public class ToolApprovalResolvedEvent implements AgentEvent {
    public static ToolApprovalResolvedEvent of(ToolApprovalRequestEvent request, ApprovalDecision decision) {
        var event = new ToolApprovalResolvedEvent();
        event.sessionId = request.sessionId;
        event.callId = request.callId;
        event.taskId = request.taskId;
        event.decision = decision;
        return event;
    }

    @NotNull
    @Property(name = "sessionId")
    public String sessionId;

    @NotNull
    @Property(name = "callId")
    public String callId;

    @Property(name = "taskId")
    public String taskId;

    @NotNull
    @Property(name = "decision")
    public ApprovalDecision decision;

    @Override
    public String sessionId() {
        return sessionId;
    }
}
