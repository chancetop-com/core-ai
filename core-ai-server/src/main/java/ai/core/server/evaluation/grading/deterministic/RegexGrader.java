package ai.core.server.evaluation.grading.deterministic;

import ai.core.server.evaluation.domain.EvalBodies;
import ai.core.server.evaluation.domain.EvalEnums;
import ai.core.server.evaluation.grading.EvalGrader;
import ai.core.server.evaluation.grading.GraderInputException;
import ai.core.server.evaluation.grading.GradingContext;

import java.util.List;
import java.util.regex.Pattern;

/**
 * Deterministic regular-expression grader with nested-quantifier protection.
 *
 * @author stephen
 */
public class RegexGrader implements EvalGrader {
    @Override
    public EvalEnums.GraderKind kind() {
        return EvalEnums.GraderKind.REGEX;
    }

    @Override
    public void validateDefinition(EvalBodies.GraderDefinition grader) {
        DeterministicGraderSupport.validateConfigJson(grader);
        var pattern = resolvePattern(grader);
        if (pattern == null || pattern.isBlank()) {
            throw new IllegalArgumentException("grader " + grader.id + " regex pattern is required");
        }
        DeterministicGraderSupport.validatePattern(pattern);
    }

    @Override
    public List<String> validateCaseRequirements(EvalBodies.GraderDefinition grader, EvalBodies.CaseBody caseBody) {
        return List.of();
    }

    @Override
    public Double grade(EvalBodies.GraderDefinition grader, GradingContext context, EvalBodies.GraderResult result) {
        var output = DeterministicGraderSupport.requireOutput(context);
        var patternText = resolvePattern(grader);
        if (patternText == null || patternText.isBlank()) {
            throw new GraderInputException("regex pattern is required");
        }
        DeterministicGraderSupport.validatePattern(patternText);
        var normalization = DeterministicGraderSupport.configString(grader, "normalization", grader.normalization);
        var normalized = DeterministicGraderSupport.normalize(output, normalization);
        return Pattern.compile(patternText).matcher(normalized).find() ? 1.0 : 0.0;
    }

    private String resolvePattern(EvalBodies.GraderDefinition grader) {
        var fromConfig = DeterministicGraderSupport.configString(grader, "pattern", grader.pattern);
        if (fromConfig != null && !fromConfig.isBlank()) return fromConfig;
        return DeterministicGraderSupport.configString(grader, "contains", grader.contains);
    }
}
