package ai.core.api.server.approval;

import core.framework.api.json.Property;
import core.framework.api.validate.NotNull;

import java.time.ZonedDateTime;

/**
 * @author Stephen
 */
public class ApprovalDecisionResponse {
    @NotNull
    @Property(name = "approval_id")
    public String approvalId;

    @NotNull
    @Property(name = "status")
    public ToolApprovalStatusView status;

    @NotNull
    @Property(name = "execution_state")
    public ToolExecutionStateView executionState;

    @Property(name = "decided_at")
    public ZonedDateTime decidedAt;

    @Property(name = "decision_external_ref")
    public String decisionExternalRef;
}
