package ai.core.server.approval;

/**
 * @author Stephen
 */
public enum ToolApprovalStatus {
    PENDING,
    APPROVED,
    REJECTED,
    EXPIRED,
    CANCELLED;

    public boolean isTerminal() {
        return this != PENDING;
    }
}
