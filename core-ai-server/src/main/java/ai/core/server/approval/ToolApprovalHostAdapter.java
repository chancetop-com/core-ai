package ai.core.server.approval;

/**
 * Host-specific extension point invoked by {@link ApprovalResumeDispatcher} and {@link ToolApprovalExpiryJob}
 * so each execution host (AGENT_RUN in Batch 1, SESSION in Batch 2) owns its resume and expiry mechanics.
 *
 * @author Stephen
 */
public interface ToolApprovalHostAdapter {
    ApprovalHostType hostType();

    void resume(ToolApprovalCheckpointRecord checkpoint, ToolApprovalRecord approval);

    void onExplicitWaitTimeoutTerminate(ToolApprovalCheckpointRecord checkpoint, ToolApprovalRecord approval);

    void onExecutionUnknownFailClosed(ToolApprovalCheckpointRecord checkpoint, ToolApprovalRecord approval, String error);
}
