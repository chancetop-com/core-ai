package ai.core.agent.guard;

/**
 * @author Lim Chen
 */
@FunctionalInterface
public interface OutcomeGrader {
    GradingResult grade(GradingInput input);
}
