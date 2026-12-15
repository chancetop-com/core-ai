package ai.core.server.evaluation.grading.model;

import ai.core.decision.DecisionQuestion;
import ai.core.server.evaluation.domain.EvalBodies;
import ai.core.server.evaluation.domain.EvalEnums;
import ai.core.server.evaluation.grading.GradingContext;

import java.util.List;

/**
 * Model-based judge grader comparing agent behavior and final output against system instructions.
 *
 * @author stephen
 */
public class TaskAdherenceGrader extends AbstractJudgeGrader {
    public TaskAdherenceGrader(EvalDecisionJudgeGateway judgeGateway) {
        super(judgeGateway);
    }

    @Override
    public EvalEnums.GraderKind kind() {
        return EvalEnums.GraderKind.TASK_ADHERENCE;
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
        var systemPrompt = context.snapshot() == null ? null : context.snapshot().systemPrompt;
        JudgePromptSupport.appendSection(sb, "Agent System Instructions",
            systemPrompt == null || systemPrompt.isBlank() ? "(no explicit system prompt)" : systemPrompt);
        JudgePromptSupport.appendInputAndOutput(sb, context);
        JudgePromptSupport.appendToolCalls(sb, context.trajectory());

        var question = DecisionQuestion.score("task_adherence",
            "Evaluate whether the agent strictly followed its system instructions, constraints, and workflow boundaries without unauthorized actions or skipped steps.",
            LIKERT_5_LEVELS);
        var decision = invoke(modelAlias, sb.toString(), List.of(question), expectedRoute, timeoutSeconds, result);
        var answer = decision.answers().get("task_adherence");
        double score = normalizeLikert5(answer);
        result.feedback = formatScoreFeedback("task_adherence", answer, score);
        return score;
    }
}
