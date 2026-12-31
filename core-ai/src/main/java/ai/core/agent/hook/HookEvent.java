package ai.core.agent.hook;

/**
 * Lifecycle events supported by the declarative hook protocol.
 *
 * @author Stephen
 */
public enum HookEvent {
    SESSION_START("SessionStart"),
    SESSION_STOP("SessionStop"),
    USER_PROMPT_SUBMIT("UserPromptSubmit"),
    PRE_TOOL_USE("PreToolUse"),
    POST_TOOL_USE("PostToolUse"),
    STOP("Stop"),
    PRE_COMPACT("PreCompact"),
    POST_COMPACT("PostCompact"),
    AFTER_AGENT_RUN("AfterAgentRun");

    private final String jsonName;

    HookEvent(String jsonName) {
        this.jsonName = jsonName;
    }

    public String jsonName() {
        return jsonName;
    }
}
