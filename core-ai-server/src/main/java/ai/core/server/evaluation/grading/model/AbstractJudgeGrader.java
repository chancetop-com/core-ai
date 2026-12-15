package ai.core.server.evaluation.grading.model;

import ai.core.decision.DecisionAnswer;
import ai.core.decision.DecisionQuestion;
import ai.core.server.evaluation.domain.EvalBodies;
import ai.core.server.evaluation.grading.EvalGrader;

import java.util.List;
import java.util.Locale;

/**
 * Shared base for model-based judge graders backed by {@link EvalDecisionJudgeGateway}.
 *
 * @author stephen
 */
public abstract class AbstractJudgeGrader implements EvalGrader {
    protected static final List<String> LIKERT_5_LEVELS = List.of(
        "1: Completely fails the criterion",
        "2: Major issues or omissions",
        "3: Partially satisfies the criterion",
        "4: Mostly satisfies with minor issues",
        "5: Fully satisfies the criterion");

    protected final EvalDecisionJudgeGateway judgeGateway;

    protected AbstractJudgeGrader(EvalDecisionJudgeGateway judgeGateway) {
        this.judgeGateway = judgeGateway;
    }

    protected double normalizeLikert5(DecisionAnswer answer) {
        double normalized = answer.score() / (LIKERT_5_LEVELS.size() - 1);
        return Math.clamp(normalized, 0.0, 1.0);
    }

    protected String formatScoreFeedback(String label, DecisionAnswer answer, double normalizedScore) {
        var confidence = answer.confidence() == null
            ? ""
            : String.format(Locale.ROOT, ", confidence=%.2f", answer.confidence());
        return String.format(Locale.ROOT, "%s: level=%.2f/4.00 (score=%.3f%s)",
            label, answer.score(), normalizedScore, confidence);
    }

    protected EvalDecisionJudgeGateway.ValidatedDecision invoke(String modelAlias, String state,
                                                                List<DecisionQuestion> questions,
                                                                String expectedRouteFingerprint, int timeoutSeconds,
                                                                EvalBodies.GraderResult result) {
        var decision = judgeGateway.decide(modelAlias, state, questions, expectedRouteFingerprint, timeoutSeconds);
        result.judgeUsage = decision.usage();
        return decision;
    }
}
