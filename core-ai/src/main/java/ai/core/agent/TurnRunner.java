package ai.core.agent;

/**
 * Carries out a whole turn in place of the model loop, for a session whose work another agent does with its own
 * models, tools and history. While it runs it reports text and tool calls the way the model loop would.
 *
 * @author xander
 */
@FunctionalInterface
public interface TurnRunner {
    /**
     * @param query the user's message; attachments are in the agent's execution context
     * @return the reply, or what there is of it when the turn was cancelled
     */
    String runTurn(Agent agent, String query);
}
