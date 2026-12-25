package ai.core.server.approval;

/**
 * @author Stephen
 */
public enum ApprovalWaitTimeoutAction {
    TERMINATE_TIMEOUT,
    REJECT_AND_CONTINUE;

    public static ApprovalWaitTimeoutAction parseOrDefault(String value) {
        if (value == null || value.isBlank()) return TERMINATE_TIMEOUT;
        try {
            return valueOf(value);
        } catch (IllegalArgumentException e) {
            return TERMINATE_TIMEOUT;
        }
    }
}
