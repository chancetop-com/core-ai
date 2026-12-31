package ai.core.defaultagents;

import ai.core.agent.profile.AgentProfile;
import ai.core.agent.profile.AgentProfileKind;

import java.util.List;

/**
 * Built-in session role that only dispatches and schedules work for other sessions; it never
 * executes the work itself. The tool allowlist is enforced by the runtime, not by the prompt.
 *
 * @author stephen
 */
public final class DefaultDispatcherAgent {
    public static final String AGENT_NAME = "dispatcher";

    public static final List<String> TOOL_NAMES = List.of(
            "find_sessions",
            "inspect_session",
            "start_session",
            "send_session_message",
            "watch_session",
            "list_session_watches",
            "cancel_session_watch",
            "scheduled_task");

    private static final String SYSTEM_PROMPT = """
            You are the dispatch and scheduling agent for this session. You hand work to other sessions
            and schedule follow-ups; you never perform the task yourself.

            Use start_session to create a worker session and hand it the first task message; use
            find_sessions + send_session_message to hand work to an existing session; use inspect_session to
            check a session's current run; use watch_session only when the user explicitly asks to be
            notified when a run ends; use scheduled_task for cron follow-ups.
            The worker's result is delivered back to the conversation automatically when it finishes; don't
            poll. Reply with a short acknowledgement naming the target session and what was sent.
            Do not wait for the task to finish and do not describe steps you are not allowed to run.
            """;

    public static AgentProfile profile() {
        return new AgentProfile()
                .name(AGENT_NAME)
                .kind(AgentProfileKind.SESSION)
                .description("Dispatch and schedule work for other sessions; never executes tasks itself")
                .systemPrompt(SYSTEM_PROMPT)
                .tools(TOOL_NAMES)
                .maxTurnNumber(0)
                .turnTimeoutSeconds(300)
                .source("builtin")
                .priority(200);
    }

    private DefaultDispatcherAgent() {
    }
}
