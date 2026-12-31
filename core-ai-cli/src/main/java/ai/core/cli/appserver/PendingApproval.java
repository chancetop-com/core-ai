package ai.core.cli.appserver;

import ai.core.api.server.session.AgentEventListener;
import ai.core.api.server.session.ToolApprovalRequestEvent;
import ai.core.api.server.session.ToolApprovalResolvedEvent;
import ai.core.session.InProcessAgentSession;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.List;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * The approvals the session waits for, oldest first. Subagents ask for their own, so there can be several and they
 * outlive the turn. A request is announced once, so a client that opens the session afterwards would show work that
 * silently times out; it asks here instead. {@code pendingApproval} is the oldest one, for clients that show a single
 * request; {@code pendingApprovals} has them all, in the shape of the live event.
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

    private static boolean sameCall(ToolApprovalRequestEvent request, String callId, String taskId) {
        return request.callId.equals(callId) && Objects.equals(request.taskId, taskId);
    }

    private final List<ToolApprovalRequestEvent> requests = new CopyOnWriteArrayList<>();

    @Override
    public void onToolApprovalRequest(ToolApprovalRequestEvent event) {
        requests.add(event);
    }

    @Override
    public void onToolApprovalResolved(ToolApprovalResolvedEvent event) {
        requests.removeIf(request -> sameCall(request, event.callId, event.taskId));
    }

    void describe(ObjectNode openState) {
        var waiting = List.copyOf(requests);
        if (waiting.isEmpty()) return;
        openState.set("pendingApproval", toNode(waiting.getFirst()));
        var all = openState.putArray("pendingApprovals");
        waiting.forEach(request -> all.add(toNode(request)));
    }

    private ObjectNode toNode(ToolApprovalRequestEvent request) {
        var node = Params.object();
        node.put("callId", request.callId);
        node.put("toolName", request.toolName);
        node.put("arguments", request.arguments);
        node.put("suggestedPattern", request.suggestedPattern);
        node.put("taskId", request.taskId);
        node.put("taskName", request.taskName);
        if (request.approvalId != null) node.put("approval_id", request.approvalId);
        return node;
    }
}
