package ai.core.cli.appserver;

import ai.core.api.server.session.ApprovalDecision;
import ai.core.api.server.session.ToolApprovalRequestEvent;
import ai.core.api.server.session.ToolApprovalResolvedEvent;
import ai.core.api.server.session.TurnCompleteEvent;
import ai.core.session.InProcessAgentSession;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

/**
 * @author xander
 */
class PendingApprovalTest {
    private final PendingApproval approval = PendingApproval.attach(mock(InProcessAgentSession.class));

    @Test
    void parallelRequestsAreHandedOutUntilEachIsResolved() {
        var first = request("functions.bash:0", "sa-1", "job A");
        var second = request("functions.bash:0", "sa-2", "job B");
        approval.onToolApprovalRequest(first);
        approval.onToolApprovalRequest(second);
        approval.onTurnComplete(TurnCompleteEvent.of("s1", "done"));
        assertEquals("[job A, job B]", waiting());

        approval.onToolApprovalResolved(ToolApprovalResolvedEvent.of(first, ApprovalDecision.APPROVE));
        assertEquals("[job B]", waiting());

        approval.onToolApprovalResolved(ToolApprovalResolvedEvent.of(second, ApprovalDecision.DENY));
        assertTrue(openState().isEmpty());
    }

    private ObjectNode openState() {
        var node = Params.object();
        approval.describe(node);
        return node;
    }

    private String waiting() {
        var state = openState();
        var names = new ArrayList<String>();
        state.path("pendingApprovals").forEach(request -> names.add(request.path("taskName").asText()));
        assertEquals(names.getFirst(), state.path("pendingApproval").path("taskName").asText());
        return names.toString();
    }

    private ToolApprovalRequestEvent request(String callId, String taskId, String taskName) {
        var event = ToolApprovalRequestEvent.of("s1", callId, "run_bash_command", "{}", null);
        event.taskId = taskId;
        event.taskName = taskName;
        return event;
    }
}
