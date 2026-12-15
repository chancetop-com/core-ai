package ai.core.server.evaluation.grading.model;

import ai.core.decision.DecisionQuestion;
import ai.core.server.evaluation.domain.EvalBodies;
import ai.core.server.evaluation.domain.EvalEnums;
import ai.core.server.evaluation.grading.GradingContext;

import java.util.List;

/**
 * Model-based judge grader evaluating whether the agent understood and resolved the user's intent.
 *
 * @author stephen
 */
public class IntentResolutionGrader extends AbstractJudgeGrader {
    public IntentResolutionGrader(EvalDecisionJudgeGateway judgeGateway) {
        super(judgeGateway);
    }

    @Override
    public EvalEnums.GraderKind kind() {
        return EvalEnums.GraderKind.INTENT_RESOLUTION;
    }

    @Override
    public void validateDefinition(EvalBodies.GraderDefinition grader) {
        var root = JudgeConfigSupport.requireObject(grader);
        JudgeConfigSupport.requireModelAlias(root, grader.id);
        JudgeConfigSupport.readTimeoutSeconds(root, grader.id);
    }

    @Override
    public List<String> validateCaseRequirements(EvalBodies.GraderDefinition grader, EvalBodies.CaseBody caseBody) {
        return List.of();
    }

    @Override
    public Double grade(EvalBodies.GraderDefinition grader, GradingContext context, EvalBodies.GraderResult result) {
        var root = JudgeConfigSupport.requireObject(grader);
        var modelAlias = JudgeConfigSupport.requireModelAlias(root, grader.id);
        int timeoutSeconds = JudgeConfigSupport.readTimeoutSeconds(root, grader.id);
        var expectedRoute = JudgeConfigSupport.resolveExpectedRouteFingerprint(grader, root);

        var sb = new StringBuilder(2048);
        JudgePromptSupport.appendInputAndOutput(sb, context);
        JudgePromptSupport.appendToolCalls(sb, context.trajectory());

        var question = DecisionQuestion.score("intent_resolution",
            "Evaluate whether the agent accurately understood the user's underlying goal and completely resolved it.",
            LIKERT_5_LEVELS);
        var decision = invoke(modelAlias, sb.toString(), List.of(question), expectedRoute, timeoutSeconds, result);
        var answer = decision.answers().get("intent_resolution");
        double score = normalizeLikert5(answer);
        result.feedback = formatScoreFeedback("intent_resolution", answer, score);
        return score;
    }
}
