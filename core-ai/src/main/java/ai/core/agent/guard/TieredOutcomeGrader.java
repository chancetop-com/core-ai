package ai.core.agent.guard;

import java.util.List;
import java.util.Map;

/**
 * @author Lim Chen
 */
public final class TieredOutcomeGrader implements OutcomeGrader {
    private static GradingResult error(Boolean valid, GraderMode mode, GradingResult decision, boolean fallback) {
        return new GradingResult(GuardStatus.GRADER_ERROR, valid, decision != null && decision.evidenceTruncated(),
            decision == null ? Map.of() : decision.probeScores(), List.of(), null, mode, false, fallback, "Outcome grader unavailable or invalid response");
    }

    private final OutcomeRubricGuardConfig config;
    private final DeterministicGrader deterministic = new DeterministicGrader();
    private final DecisionGrader decision;
    private final LlmJudgeGrader judge;
    private final JsonPathEscalationMatcher escalation;

    public TieredOutcomeGrader(OutcomeRubricGuardConfig config) {
        this.config = config;
        decision = new DecisionGrader(config);
        judge = new LlmJudgeGrader(config);
        escalation = new JsonPathEscalationMatcher(config.escalationTriggerJsonPaths());
    }

    @Override
    public GradingResult grade(GradingInput input) {
        var first = deterministic.grade(input);
        if (first.status() != GuardStatus.SATISFIED) return combine(first, first.schemaValid(), null);
        GradingResult second = null;
        boolean fallback = false;
        try {
            if (config.graderMode() != GraderMode.LLM_ONLY) {
                second = decision.grade(input);
                boolean required = escalation.matches(input.candidateOutput())
                    || config.onGraderError() == OnGraderError.FAIL_CLOSED && second.evidenceTruncated();
                if (config.graderMode() == GraderMode.DECISION_ONLY) {
                    return required ? error(first.schemaValid(), config.graderMode(), second, false) : combine(second, first.schemaValid(), null);
                }
                if (!required && second.status() == GuardStatus.SATISFIED) return combine(second, first.schemaValid(), null);
                fallback = true;
            }
            if (OutcomeRubricGuard.exhausted(input.executionContext(), input.executionContext().getRunBudget())) {
                return error(first.schemaValid(), config.graderMode(), second, false);
            }
            return combine(judge.grade(input), first.schemaValid(), second);
        } catch (RuntimeException e) {
            return error(first.schemaValid(), config.graderMode(), second, fallback);
        }
    }

    private GradingResult combine(GradingResult verdict, Boolean valid, GradingResult previous) {
        var scores = previous == null ? verdict.probeScores() : previous.probeScores();
        return new GradingResult(verdict.status(), valid, verdict.evidenceTruncated(), scores, verdict.failedCriteria(),
            verdict.feedbackMessage(), config.graderMode(), verdict.graderDegraded(), previous != null, verdict.errorMessage());
    }
}
