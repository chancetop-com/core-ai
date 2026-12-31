package ai.core.session;

import java.io.Serial;

/**
 * @author stephen
 */
public class ToolCallDeniedException extends RuntimeException {
    @Serial
    private static final long serialVersionUID = 5765908037036453668L;

    public static ToolCallDeniedException unanswered(String toolName, long minutes) {
        return new ToolCallDeniedException(Reason.UNANSWERED, toolName,
                toolName + ", nobody answered the approval request within " + minutes + " minutes");
    }

    public static ToolCallDeniedException savedRule(String toolName) {
        return new ToolCallDeniedException(Reason.SAVED_RULE, toolName,
                toolName + ", a saved permission rule always denies it");
    }

    public static ToolCallDeniedException cancelled(String toolName) {
        return new ToolCallDeniedException(Reason.CANCELLED, toolName,
                toolName + ", its agent was cancelled");
    }

    private final Reason reason;
    private final String toolName;

    public ToolCallDeniedException(String toolName) {
        this(Reason.REFUSED, toolName, toolName);
    }

    private ToolCallDeniedException(Reason reason, String toolName, String detail) {
        super("denied: " + detail);
        this.reason = reason;
        this.toolName = toolName;
    }

    public Reason reason() {
        return reason;
    }

    public String toolName() {
        return toolName;
    }

    public enum Reason {
        REFUSED,
        SAVED_RULE,
        UNANSWERED,
        CANCELLED
    }
}
