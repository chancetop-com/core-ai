package ai.core.agent;

import ai.core.agent.internal.AgentHelper;
import ai.core.llm.domain.Message;
import ai.core.llm.domain.RoleType;

/**
 * A turn done by a {@link TurnRunner}. The conversation is kept for titles, listings and exports only; no model is
 * called with it, so it holds what was said and none of the tool calls.
 *
 * @author xander
 */
final class ExternalTurn {
    static void run(Agent agent, String query) {
        agent.addMessage(AgentHelper.buildUserMessage(query, agent.getExecutionContext()));
        answer(agent, query);
    }

    /** For a message that is part of the conversation already. */
    static String answer(Agent agent, String query) {
        var reply = agent.turnRunner.runTurn(agent, query);
        if (reply != null && !reply.isBlank()) agent.addMessage(Message.of(RoleType.ASSISTANT, reply));
        agent.setOutput(reply);
        return reply;
    }

    private ExternalTurn() {
    }
}
