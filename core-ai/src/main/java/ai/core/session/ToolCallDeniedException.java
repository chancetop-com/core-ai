package ai.core.session;

import java.io.Serial;

/**
 * @author stephen
 */
public class ToolCallDeniedException extends RuntimeException {
    @Serial
    private static final long serialVersionUID = 5765908037036453668L;

    public static ToolCallDeniedException unanswered(String toolName, long minutes) {
        return new ToolCallDeniedException(toolName, "nobody answered the approval request within " + minutes + " minutes");
    }

    public static ToolCallDeniedException savedRule(String toolName) {
        return new ToolCallDeniedException(toolName, "a saved permission rule always denies it");
    }

    public ToolCallDeniedException(String toolName) {
        super("denied: " + toolName);
    }

    private ToolCallDeniedException(String toolName, String reason) {
        super("denied: " + toolName + ", " + reason);
    }
}
