package ai.core.server.evaluation.grading.model;

import ai.core.decision.DecisionQuestion;
import ai.core.server.evaluation.domain.EvalBodies;
import ai.core.server.evaluation.domain.EvalEnums;
import ai.core.server.evaluation.grading.GraderInputException;
import ai.core.server.evaluation.grading.GradingContext;
import com.fasterxml.jackson.databind.JsonNode;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Rubric-based LLM judge grader supporting static suite rubrics, per-case rubrics,
 * and {@code LIKERT_5} or {@code BINARY} decision scales.
 *
 * @author stephen
 */
public class LlmRubricGrader extends AbstractJudgeGrader {
    private static final Set<String> SCALES = Set.of("BINARY", "LIKERT_5");

    public LlmRubricGrader(EvalDecisionJudgeGateway judgeGateway) {
        super(judgeGateway);
    }

    @Override
    public EvalEnums.GraderKind kind() {
        return EvalEnums.GraderKind.LLM_RUBRIC;
    }

    @Override
    public void validateDefinition(EvalBodies.GraderDefinition grader) {
        var root = JudgeConfigSupport.requireObject(grader);
        JudgeConfigSupport.requireModelAlias(root, grader.id);
        JudgeConfigSupport.readTimeoutSeconds(root, grader.id);
        JudgeConfigSupport.optionalEnum(root, "scale", "LIKERT_5", SCALES, grader.id);
        boolean useCaseRubric = JudgeConfigSupport.optionalBoolean(root, "useCaseRubric", true, grader.id);
        var rubricPrompt = JudgeConfigSupport.optionalString(root, "rubricPrompt", grader.id);
        if (!useCaseRubric && (rubricPrompt == null || rubricPrompt.isBlank())) {
            throw new IllegalArgumentException("grader " + grader.id + " requires config.rubricPrompt when useCaseRubric is false");
        }
    }

    @Override
    public List<String> validateCaseRequirements(EvalBodies.GraderDefinition grader, EvalBodies.CaseBody caseBody) {
        var root = JudgeConfigSupport.requireObject(grader);
        var rubricPrompt = JudgeConfigSupport.optionalString(root, "rubricPrompt", grader.id);
        boolean useCaseRubric = JudgeConfigSupport.optionalBoolean(root, "useCaseRubric", true, grader.id);
        boolean hasCaseRubric = caseBody != null && caseBody.reference != null
            && caseBody.reference.rubric != null && !caseBody.reference.rubric.isBlank();
        if ((rubricPrompt == null || rubricPrompt.isBlank()) && (!useCaseRubric || !hasCaseRubric)) {
            return List.of("grader " + grader.id + " requires reference.rubric or config.rubricPrompt");
        }
        return List.of();
    }

    @Override
    public Double grade(EvalBodies.GraderDefinition grader, GradingContext context, EvalBodies.GraderResult result) {
        var root = JudgeConfigSupport.requireObject(grader);
        var modelAlias = JudgeConfigSupport.requireModelAlias(root, grader.id);
        int timeoutSeconds = JudgeConfigSupport.readTimeoutSeconds(root, grader.id);
        var scale = JudgeConfigSupport.optionalEnum(root, "scale", "LIKERT_5", SCALES, grader.id);
        var expectedRoute = JudgeConfigSupport.resolveExpectedRouteFingerprint(grader, root);
        var rubric = resolveRubric(root, grader.id, context.evalCase());
        var state = buildState(context, rubric);
        if ("BINARY".equals(scale)) {
            var question = DecisionQuestion.choice("rubric_verdict",
                "Evaluate whether the agent output satisfies the rubric. Choose PASS if satisfied, otherwise FAIL.",
                Map.of("PASS", "Output satisfies all rubric requirements", "FAIL", "Output fails one or more rubric requirements"));
            var decision = invoke(modelAlias, state, List.of(question), expectedRoute, timeoutSeconds, result);
            var answer = decision.answers().get("rubric_verdict");
            double score = "PASS".equals(answer.choice()) ? 1.0 : 0.0;
            Double probability = answer.probability();
            if (probability == null) probability = score;
            result.feedback = String.format(Locale.ROOT, "rubric_verdict=%s (probability=%.2f)",
                answer.choice(), probability);
            return score;
        }
        var question = DecisionQuestion.score("rubric_score",
            "Rate how well the agent output satisfies the evaluation rubric on the 5-point scale.",
            LIKERT_5_LEVELS);
        var decision = invoke(modelAlias, state, List.of(question), expectedRoute, timeoutSeconds, result);
        var answer = decision.answers().get("rubric_score");
        double score = normalizeLikert5(answer);
        result.feedback = formatScoreFeedback("rubric_score", answer, score);
        return score;
    }

    private String resolveRubric(JsonNode root, String graderId, EvalBodies.CaseBody caseBody) {
        var staticRubric = JudgeConfigSupport.optionalString(root, "rubricPrompt", graderId);
        boolean useCaseRubric = JudgeConfigSupport.optionalBoolean(root, "useCaseRubric", true, graderId);
        var caseRubric = caseBody == null || caseBody.reference == null ? null : caseBody.reference.rubric;
        var sb = new StringBuilder(512);
        if (staticRubric != null && !staticRubric.isBlank()) {
            sb.append(staticRubric.trim());
        }
        if (useCaseRubric && caseRubric != null && !caseRubric.isBlank()) {
            if (!sb.isEmpty()) sb.append("\n\n");
            sb.append("Case Rubric:\n").append(caseRubric.trim());
        }
        if (sb.isEmpty()) {
            throw new GraderInputException("rubric is required for LLM_RUBRIC");
        }
        return sb.toString();
    }

    private String buildState(GradingContext context, String rubric) {
        var sb = new StringBuilder(2048);
        JudgePromptSupport.appendSection(sb, "Evaluation Rubric", rubric);
        JudgePromptSupport.appendInputAndOutput(sb, context);
        if (context.evalCase() != null && context.evalCase().reference != null) {
            JudgePromptSupport.appendSection(sb, "Reference Output", context.evalCase().reference.output);
        }
        JudgePromptSupport.appendToolCalls(sb, context.trajectory());
        return sb.toString();
    }
}
