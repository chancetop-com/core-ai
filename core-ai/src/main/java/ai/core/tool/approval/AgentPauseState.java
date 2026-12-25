package ai.core.tool.approval;

import ai.core.llm.domain.FunctionCall;

import java.util.List;

/**
 * @author Stephen
 */
public final class AgentPauseState {
    private final PendingToolApproval pendingApproval;
    private final FunctionCall pendingCall;
    private List<FunctionCall> remainingCalls = List.of();
    private AgentHarnessSnapshot harnessSnapshot;
    private String sessionTurnId;
    private String sessionCommandMode;

    public AgentPauseState(PendingToolApproval pendingApproval, FunctionCall pendingCall) {
        this.pendingApproval = pendingApproval;
        this.pendingCall = pendingCall;
    }

    public PendingToolApproval getPendingApproval() {
        return pendingApproval;
    }

    public FunctionCall getPendingCall() {
        return pendingCall;
    }

    public List<FunctionCall> getRemainingCalls() {
        return remainingCalls;
    }

    public void setRemainingCalls(List<FunctionCall> remainingCalls) {
        this.remainingCalls = remainingCalls == null ? List.of() : List.copyOf(remainingCalls);
    }

    public AgentHarnessSnapshot getHarnessSnapshot() {
        return harnessSnapshot;
    }

    public void setHarnessSnapshot(AgentHarnessSnapshot harnessSnapshot) {
        this.harnessSnapshot = harnessSnapshot;
    }

    public String getSessionTurnId() {
        return sessionTurnId;
    }

    public void setSessionTurnId(String sessionTurnId) {
        this.sessionTurnId = sessionTurnId;
    }

    public String getSessionCommandMode() {
        return sessionCommandMode;
    }

    public void setSessionCommandMode(String sessionCommandMode) {
        this.sessionCommandMode = sessionCommandMode;
    }
}
