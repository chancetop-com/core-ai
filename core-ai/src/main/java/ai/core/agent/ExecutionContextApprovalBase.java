package ai.core.agent;

import ai.core.tool.approval.AgentPauseState;
import ai.core.tool.approval.ToolApprovalPolicy;

/**
 * @author Stephen
 */
abstract class ExecutionContextApprovalBase {
    private ToolApprovalPolicy toolApprovalPolicy = ToolApprovalPolicy.AUTO_ALL;
    private volatile AgentPauseState pauseState;

    public ToolApprovalPolicy getToolApprovalPolicy() {
        return toolApprovalPolicy == null ? ToolApprovalPolicy.AUTO_ALL : toolApprovalPolicy;
    }

    public void setToolApprovalPolicy(ToolApprovalPolicy toolApprovalPolicy) {
        this.toolApprovalPolicy = toolApprovalPolicy == null ? ToolApprovalPolicy.AUTO_ALL : toolApprovalPolicy;
    }

    public AgentPauseState getPauseState() {
        return pauseState;
    }

    public void setPauseState(AgentPauseState pauseState) {
        this.pauseState = pauseState;
    }

    public boolean hasPendingApproval() {
        return pauseState != null && pauseState.getPendingApproval() != null;
    }

    public void clearPauseState() {
        this.pauseState = null;
    }
}
