package ai.core.agent.profile;

/**
 * Whether an agent profile describes a subagent type or a top-level session role.
 *
 * @author stephen
 */
public enum AgentProfileKind {
    SUBAGENT,
    SESSION;

    public static AgentProfileKind from(String value) {
        if (value == null || value.isBlank()) return SUBAGENT;
        return "session".equalsIgnoreCase(value.trim()) ? SESSION : SUBAGENT;
    }
}
