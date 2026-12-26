package ai.core.cli.appserver;

import ai.core.api.server.session.AgentEventListener;
import ai.core.api.server.session.ErrorEvent;
import ai.core.api.server.session.ToolApprovalRequestEvent;
import ai.core.api.server.session.ToolResultEvent;
import ai.core.api.server.session.TurnCompleteEvent;
import ai.core.session.InProcessAgentSession;
import com.fasterxml.jackson.databind.node.ObjectNode;

/**
 * The approval the running turn is parked on. The request is announced once, so a client that opens the
 * session afterwards would show a working turn that silently times out; it asks here instead.
 *
 * @author xander
 */
final class PendingApproval implements AgentEventListener {
    /** Call it before anything that tells a client about the request: the client may ask for it right away. */
    static PendingApproval attach(InProcessAgentSession session) {
        var approval = new PendingApproval();
        session.onEvent(approval);
        return approval;
    }

    private volatile ToolApprovalRequestEvent request;

    @Override
    public void onToolApprovalRequest(ToolApprovalRequestEvent event) {
        request = event;
    }

    @Override
    public void onToolResult(ToolResultEvent event) {
        answered(event.callId);
    }

    @Override
    public void onTurnComplete(TurnCompleteEvent event) {
        request = null;
    }

    @Override
    public void onError(ErrorEvent event) {
        request = null;
    }

    void answered(String callId) {
        var current = request;
        if (current != null && current.callId.equals(callId)) request = null;
    }

    /** @return the request in the shape of its live event, or null when nothing waits */
    ObjectNode toNode() {
        var current = request;
        if (current == null) return null;
        var node = Params.object();
        node.put("callId", current.callId);
        node.put("toolName", current.toolName);
        node.put("arguments", current.arguments);
        node.put("suggestedPattern", current.suggestedPattern);
        return node;
    }
}
