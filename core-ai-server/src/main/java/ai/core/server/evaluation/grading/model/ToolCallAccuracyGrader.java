package ai.core.server.evaluation.grading.model;

import ai.core.decision.DecisionQuestion;
import ai.core.server.evaluation.domain.EvalBodies;
import ai.core.server.evaluation.domain.EvalEnums;
import ai.core.server.evaluation.grading.GradingContext;

import java.util.List;

/**
 * Model-based judge grader evaluating tool selection relevance, argument accuracy,
 * tool output utilization, and redundant call discipline.
 *
 * @author stephen
 */
public class ToolCallAccuracyGrader extends AbstractJudgeGrader {
    public ToolCallAccuracyGrader(EvalDecisionJudgeGateway judgeGateway) {
        super(judgeGateway);
    }

    @Override
    public EvalEnums.GraderKind kind() {
        return EvalEnums.GraderKind.TOOL_CALL_ACCURACY;
    }

    @Override
    public void validateDefinition(EvalBodies.GraderDefinition grader) {
        var root = JudgeConfigSupport.requireObject(grader);
        JudgeConfigSupport.requireModelAlias(root, grader.id);
        JudgeConfigSupport.readTimeoutSeconds(root, grader.id);
        JudgeConfigSupport.optionalBoolean(root, "checkOutputUtilization", true, grader.id);
        JudgeConfigSupport.optionalNonNegativeInt(root, "maxRedundantCalls", grader.id);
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
        boolean checkUtilization = JudgeConfigSupport.optionalBoolean(root, "checkOutputUtilization", true, grader.id);
        var maxRedundant = JudgeConfigSupport.optionalNonNegativeInt(root, "maxRedundantCalls", grader.id);
        var expectedRoute = JudgeConfigSupport.resolveExpectedRouteFingerprint(grader, root);

        int callCount = context.trajectory() == null || context.trajectory().toolCalls == null
            ? 0 : context.trajectory().toolCalls.size();
        var metric = new EvalBodies.MetricValue();
        metric.name = "tool_call_count";
        metric.value = (double) callCount;
        metric.unit = "count";
        metric.direction = "LOWER_IS_BETTER";
        result.metrics.add(metric);

        var sb = new StringBuilder(2048);
        JudgePromptSupport.appendDeclaredTools(sb, context.snapshot());
        JudgePromptSupport.appendInputAndOutput(sb, context);
        JudgePromptSupport.appendToolCalls(sb, context.trajectory());

        var instructions = buildInstructions(checkUtilization, maxRedundant);
        var question = DecisionQuestion.score("tool_call_accuracy", instructions, LIKERT_5_LEVELS);
        var decision = invoke(modelAlias, sb.toString(), List.of(question), expectedRoute, timeoutSeconds, result);
        var answer = decision.answers().get("tool_call_accuracy");
        double score = normalizeLikert5(answer);
        result.feedback = formatScoreFeedback("tool_call_accuracy", answer, score);
        return score;
    }

    private String buildInstructions(boolean checkUtilization, Integer maxRedundant) {
        var sb = new StringBuilder(512);
        sb.append("Evaluate the agent's tool calling quality across: "
            + "(1) tool selection relevance against declared tools and user intent, "
            + "(2) parameter schema validity and accurate extraction of values from context");
        if (checkUtilization) {
            sb.append(", (3) whether tool outputs were accurately incorporated into the final response");
        }
        if (maxRedundant != null) {
            sb.append(", (4) penalize redundant or repetitive tool calls exceeding ")
                .append(maxRedundant).append(" redundant invocations");
        } else {
            sb.append(", (4) penalize unnecessary or repetitive tool calls");
        }
        sb.append('.');
        return sb.toString();
    }
}
