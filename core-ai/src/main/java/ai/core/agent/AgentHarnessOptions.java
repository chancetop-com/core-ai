package ai.core.agent;

import ai.core.agent.budget.RunBudget;

import java.util.function.Supplier;

/**
 * @author Lim Chen
 */
public record AgentHarnessOptions(boolean decideFailClosed, Supplier<RunBudget> budgetFactory) {
    public static final String TURN_INDEX = ExecutionContext.INTERNAL_VARIABLE_PREFIX + "harness_turn_index";
    public static final String DECISION_FAILURE = ExecutionContext.INTERNAL_VARIABLE_PREFIX + "harness_decision_failure";

    public static AgentHarnessOptions defaults() {
        return new AgentHarnessOptions(false, null);
    }
}
