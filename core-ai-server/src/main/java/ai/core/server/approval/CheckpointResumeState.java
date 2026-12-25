package ai.core.server.approval;

/**
 * @author Stephen
 */
public enum CheckpointResumeState {
    WAITING,
    READY,
    CLAIMED,
    COMPLETED,
    FAILED,
    CANCELLED
}
