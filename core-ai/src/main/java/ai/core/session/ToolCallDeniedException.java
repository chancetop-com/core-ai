package ai.core.session;

import java.io.Serial;

/**
 * @author stephen
 */
public class ToolCallDeniedException extends RuntimeException {
    @Serial
    private static final long serialVersionUID = 5765908037036453668L;

    public static ToolCallDeniedException unanswered(String toolName, long minutes) {
        return new ToolCallDeniedException(Reason.UNANSWERED, toolName + ", nobody answered the approval request within " + minutes + " minutes");
    }

    public static ToolCallDeniedException savedRule(String toolName) {
        return new ToolCallDeniedException(Reason.REFUSED, toolName + ", a saved permission rule always denies it");
    }

    public static ToolCallDeniedException cancelled(String toolName) {
        return new ToolCallDeniedException(Reason.CANCELLED, toolName + ", its agent was cancelled");
    }

    private final Reason reason;

    public ToolCallDeniedException(String toolName) {
        this(Reason.REFUSED, toolName);
    }

    private ToolCallDeniedException(Reason reason, String detail) {
        super("denied: " + detail);
        this.reason = reason;
    }

    public Reason reason() {
        return reason;
    }

    public enum Reason {
        REFUSED,
        UNANSWERED,
        CANCELLED
    }
}
