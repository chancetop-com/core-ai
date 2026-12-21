package ai.core.event;

import java.util.Set;

/**
 * @author stephen
 */
public final class EventTypes {
    public static final String SUBJECT_AGENT_RUN = "agent.run";
    public static final String AGENT_RUN_PREFIX = "agent.run.";
    public static final String AGENT_RUN_STARTED = "agent.run.started";
    public static final String AGENT_RUN_ENDED = "agent.run.ended";
    public static final String AGENT_RUN_WAITING_FOR_INPUT = "agent.run.waiting_for_input";
    public static final String AGENT_RUN_CUSTOM_MILESTONE = "agent.run.custom_milestone";
    public static final String AGENT_RUN_TOOL_FAILED = "agent.run.tool_failed";
    public static final String AGENT_RUN_STEP_COMPLETED = "agent.run.step_completed";
    public static final String AGENT_RUN_STATE_CHANGED = "agent.run.state_changed";
    public static final String AGENT_RUN_CANCEL_REQUESTED = "agent.run.cancel_requested";

    public static final int DEFAULT_SCHEMA_VERSION = 1;

    public static final Set<String> KNOWN_TERMINAL_OUTCOMES = Set.of(
            "completed", "failed", "timeout", "cancelled", "rejected", "skipped");

    public static final Set<String> KNOWN_TYPES = Set.of(
            AGENT_RUN_STARTED,
            AGENT_RUN_ENDED,
            AGENT_RUN_WAITING_FOR_INPUT,
            AGENT_RUN_CUSTOM_MILESTONE,
            AGENT_RUN_TOOL_FAILED,
            AGENT_RUN_STEP_COMPLETED,
            AGENT_RUN_STATE_CHANGED,
            AGENT_RUN_CANCEL_REQUESTED);

    public static final Set<String> KNOWN_NAMESPACES = Set.of(AGENT_RUN_PREFIX);

    private EventTypes() {
    }
}
