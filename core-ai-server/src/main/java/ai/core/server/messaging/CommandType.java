package ai.core.server.messaging;

/**
 * @author stephen
 */
public enum CommandType {
    SEND_MESSAGE,
    TASK_NOTIFICATION,
    AGENT_EVENT_TRIGGER,
    APPROVE_TOOL,
    RESUME_APPROVAL,
    CANCEL_TURN,
    CLOSE_SESSION,
    LOAD_TOOLS,
    LOAD_SKILLS,
    UNLOAD_SKILLS,
    LOAD_SUB_AGENTS,
    GENERATE_AGENT_DRAFT,
    A2A_START_TASK,
    A2A_CANCEL_TASK,
    A2A_RESUME_TASK,
    SANDBOX_CATALOG,
    SANDBOX_TOOL_CALL,
    SANDBOX_TOOL_POLL,
    CANCEL_INVOCATION,
    CANCEL_AGENT_RUN;

    public boolean rpc() {
        return switch (this) {
            case LOAD_TOOLS, LOAD_SKILLS, UNLOAD_SKILLS, LOAD_SUB_AGENTS, GENERATE_AGENT_DRAFT,
                 A2A_START_TASK, A2A_CANCEL_TASK, A2A_RESUME_TASK,
                 SANDBOX_CATALOG, SANDBOX_TOOL_CALL, SANDBOX_TOOL_POLL,
                 CANCEL_INVOCATION, CANCEL_AGENT_RUN -> true;
            default -> false;
        };
    }
}
