package ai.core.agent.guard;

import ai.core.agent.ExecutionContext;

import java.util.List;

/**
 * @author Lim Chen
 */
public record GradingInput(String taskInput, String candidateOutput, List<ToolEvidenceRecord> runToolResults,
                           String rubric, List<OutcomeProbe> probes, String responseSchema, List<String> requiredEvidenceTools,
                           List<String> priorFailedCriteria, int iterationIndex, ExecutionContext executionContext) {
    public GradingInput {
        runToolResults = runToolResults == null ? List.of() : List.copyOf(runToolResults);
        probes = probes == null ? List.of() : List.copyOf(probes);
        requiredEvidenceTools = requiredEvidenceTools == null ? List.of() : List.copyOf(requiredEvidenceTools);
        priorFailedCriteria = priorFailedCriteria == null ? List.of() : List.copyOf(priorFailedCriteria);
    }
}
