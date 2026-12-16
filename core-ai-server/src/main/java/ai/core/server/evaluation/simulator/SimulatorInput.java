package ai.core.server.evaluation.simulator;

import ai.core.server.evaluation.domain.EvalBodies;

import java.util.List;

/**
 * Strongly-typed allowlist input for {@link EvalUserSimulator}. Contains only scenario
 * configuration and plain-text conversation history to prevent oracle leakage by construction.
 *
 * @author stephen
 */
public record SimulatorInput(
    String startingPrompt,
    String conversationPlan,
    String userPersona,
    int maxUserTurns,
    int nextUserTurn,
    List<TurnSummary> history,
    String model,
    double temperature
) {
    private static final int DEFAULT_MAX_USER_TURNS = 5;

    public static SimulatorInput fromScenario(EvalBodies.ConversationScenario scenario,
                                              int nextUserTurn,
                                              List<TurnSummary> history,
                                              String model,
                                              double temperature) {
        return new SimulatorInput(
            scenario.startingPrompt,
            scenario.conversationPlan,
            scenario.userPersona,
            scenario.maxUserTurns == null ? DEFAULT_MAX_USER_TURNS : scenario.maxUserTurns,
            nextUserTurn,
            history == null ? List.of() : List.copyOf(history),
            model,
            temperature
        );
    }

    public record TurnSummary(int userTurnIndex, String userMessage, String agentResponse) {
    }
}
