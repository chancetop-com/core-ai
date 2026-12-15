package ai.core.server.evaluation.grading.model;

import ai.core.decision.DecisionQuestion;
import ai.core.server.evaluation.domain.EvalBodies;
import ai.core.server.evaluation.domain.EvalEnums;
import ai.core.server.evaluation.grading.GraderInputException;
import ai.core.server.evaluation.grading.GradingContext;

import java.util.List;
import java.util.Set;

/**
 * Model-based judge grader verifying that factual claims in the agent's final output are grounded
 * in tool outputs and/or reference context documents.
 *
 * @author stephen
 */
public class GroundednessGrader extends AbstractJudgeGrader {
    private static final Set<String> GROUNDING_SOURCES = Set.of("AUTO", "TOOL_RESULTS", "CONTEXT_DOCS");

    public GroundednessGrader(EvalDecisionJudgeGateway judgeGateway) {
        super(judgeGateway);
    }

    @Override
    public EvalEnums.GraderKind kind() {
        return EvalEnums.GraderKind.GROUNDEDNESS;
    }

    @Override
    public void validateDefinition(EvalBodies.GraderDefinition grader) {
        var root = JudgeConfigSupport.requireObject(grader);
        JudgeConfigSupport.requireModelAlias(root, grader.id);
        JudgeConfigSupport.readTimeoutSeconds(root, grader.id);
        JudgeConfigSupport.optionalEnum(root, "groundingSource", "AUTO", GROUNDING_SOURCES, grader.id);
    }

    @Override
    public List<String> validateCaseRequirements(EvalBodies.GraderDefinition grader, EvalBodies.CaseBody caseBody) {
        var root = JudgeConfigSupport.requireObject(grader);
        var source = JudgeConfigSupport.optionalEnum(root, "groundingSource", "AUTO", GROUNDING_SOURCES, grader.id);
        if ("CONTEXT_DOCS".equals(source)) {
            var docs = caseBody == null || caseBody.reference == null ? null : caseBody.reference.contextDocuments;
            if (docs == null || docs.isEmpty()) {
                return List.of("grader " + grader.id + " requires reference.context_documents when groundingSource is CONTEXT_DOCS");
            }
        }
        return List.of();
    }

    @Override
    public Double grade(EvalBodies.GraderDefinition grader, GradingContext context, EvalBodies.GraderResult result) {
        var root = JudgeConfigSupport.requireObject(grader);
        var modelAlias = JudgeConfigSupport.requireModelAlias(root, grader.id);
        int timeoutSeconds = JudgeConfigSupport.readTimeoutSeconds(root, grader.id);
        var source = JudgeConfigSupport.optionalEnum(root, "groundingSource", "AUTO", GROUNDING_SOURCES, grader.id);
        var expectedRoute = JudgeConfigSupport.resolveExpectedRouteFingerprint(grader, root);

        var groundingText = resolveGroundingEvidence(source, context);
        if (groundingText == null || groundingText.isBlank()) {
            throw new GraderInputException("no grounding evidence available for groundingSource=" + source);
        }
        var sb = new StringBuilder(2048);
        JudgePromptSupport.appendSection(sb, "Grounding Evidence", groundingText);
        JudgePromptSupport.appendInputAndOutput(sb, context);

        var question = DecisionQuestion.score("groundedness",
            "Evaluate whether every factual claim in the agent's final output is strictly supported by the grounding evidence without fabrication or hallucination.",
            LIKERT_5_LEVELS);
        var decision = invoke(modelAlias, sb.toString(), List.of(question), expectedRoute, timeoutSeconds, result);
        var answer = decision.answers().get("groundedness");
        double score = normalizeLikert5(answer);
        result.feedback = formatScoreFeedback("groundedness", answer, score);
        return score;
    }

    private String resolveGroundingEvidence(String source, GradingContext context) {
        var docs = context.evalCase() == null || context.evalCase().reference == null
            ? null : context.evalCase().reference.contextDocuments;
        var docText = JudgePromptSupport.formatDocuments(docs);
        var toolText = JudgePromptSupport.collectToolResults(context.trajectory());
        return switch (source) {
            case "CONTEXT_DOCS" -> docText;
            case "TOOL_RESULTS" -> toolText;
            default -> joinEvidence(docText, toolText);
        };
    }

    private String joinEvidence(String docText, String toolText) {
        var sb = new StringBuilder(1024);
        if (docText != null && !docText.isBlank()) {
            sb.append(docText);
        }
        if (toolText != null && !toolText.isBlank()) {
            if (!sb.isEmpty()) sb.append('\n');
            sb.append(toolText);
        }
        return sb.isEmpty() ? null : sb.toString();
    }
}
