package ai.core.agent.guard;

import ai.core.agent.Agent;
import ai.core.agent.ExecutionContext;
import ai.core.agent.budget.RunBudget;

import java.util.List;
import java.util.function.BooleanSupplier;

/**
 * @author Lim Chen
 */
public record CompletionGuardContext(Agent agent, ExecutionContext executionContext, String taskInput, String candidateOutput,
                                     List<ToolEvidenceRecord> runToolResults, int iterationIndex, List<String> priorFailedCriteria,
                                     int remainingTurns, BooleanSupplier canInject, RunBudget runBudget) {
    public CompletionGuardContext {
        runToolResults = runToolResults == null ? List.of() : List.copyOf(runToolResults);
        priorFailedCriteria = priorFailedCriteria == null ? List.of() : List.copyOf(priorFailedCriteria);
    }
}
