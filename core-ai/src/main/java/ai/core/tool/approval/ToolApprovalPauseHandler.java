package ai.core.tool.approval;

import ai.core.agent.Agent;

/**
 * @author Stephen
 */
@FunctionalInterface
public interface ToolApprovalPauseHandler {
    ApprovalPauseAck onPaused(Agent agent, AgentPauseState pauseState, AgentHarnessSnapshot harnessSnapshot);

    record ApprovalPauseAck(String approvalId, String approvalPageUrl, String waitExpiresAt) {
    }
}
