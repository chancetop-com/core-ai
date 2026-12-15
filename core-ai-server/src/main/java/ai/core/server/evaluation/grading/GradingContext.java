package ai.core.server.evaluation.grading;

import ai.core.server.evaluation.domain.EvalBodies;
import ai.core.server.evaluation.domain.EvalEnums;

/**
 * Immutable input evidence passed to each grader implementation during trial evaluation.
 *
 * @author stephen
 */
public record GradingContext(EvalBodies.CaseBody evalCase, EvalBodies.CandidateSnapshotBody snapshot,
                             EvalEnums.ExecutionResult executionResult, String actualOutput,
                             EvalBodies.EvalTrajectory trajectory, String artifactsJson,
                             EvalBodies.TrialUsage usage, Long durationMs, String graderSuiteId) {
    public static GradingContext ofOutput(EvalBodies.CaseBody evalCase, String actualOutput,
                                          EvalEnums.ExecutionResult executionResult, String graderSuiteId) {
        return new GradingContext(evalCase, null, executionResult, actualOutput, null, null, null, null, graderSuiteId);
    }
}
