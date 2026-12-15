package ai.core.server.evaluation.grading;

import ai.core.server.evaluation.domain.EvalBodies;
import ai.core.server.evaluation.domain.EvalEnums;

import java.util.List;

/**
 * Pluggable grader SPI for validating definitions, checking case prerequisites, and scoring trials.
 *
 * @author stephen
 */
public interface EvalGrader {
    EvalEnums.GraderKind kind();

    void validateDefinition(EvalBodies.GraderDefinition grader);

    List<String> validateCaseRequirements(EvalBodies.GraderDefinition grader, EvalBodies.CaseBody caseBody);

    Double grade(EvalBodies.GraderDefinition grader, GradingContext context, EvalBodies.GraderResult result);
}
