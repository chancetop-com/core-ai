package ai.core.server.evaluation.grading.deterministic;

import ai.core.server.evaluation.domain.EvalBodies;
import ai.core.server.evaluation.domain.EvalEnums;
import ai.core.server.evaluation.grading.EvalGrader;
import ai.core.server.evaluation.grading.GradingContext;

import java.util.List;

/**
 * Deterministic substring-match grader against reference output or accepted answers.
 *
 * @author stephen
 */
public class ContainsGrader implements EvalGrader {
    @Override
    public EvalEnums.GraderKind kind() {
        return EvalEnums.GraderKind.CONTAINS;
    }

    @Override
    public void validateDefinition(EvalBodies.GraderDefinition grader) {
        DeterministicGraderSupport.validateConfigJson(grader);
    }

    @Override
    public List<String> validateCaseRequirements(EvalBodies.GraderDefinition grader, EvalBodies.CaseBody caseBody) {
        return DeterministicGraderSupport.validateReferenceTextRequirements(grader, caseBody);
    }

    @Override
    public Double grade(EvalBodies.GraderDefinition grader, GradingContext context, EvalBodies.GraderResult result) {
        var output = DeterministicGraderSupport.requireOutput(context);
        var normalization = DeterministicGraderSupport.configString(grader, "normalization", grader.normalization);
        var candidates = DeterministicGraderSupport.referenceCandidates(context.evalCase(), "CONTAINS");
        var normalizedOutput = DeterministicGraderSupport.normalize(output, normalization);
        for (var candidate : candidates) {
            if (normalizedOutput.contains(DeterministicGraderSupport.normalize(candidate, normalization))) {
                return 1.0;
            }
        }
        return 0.0;
    }
}
