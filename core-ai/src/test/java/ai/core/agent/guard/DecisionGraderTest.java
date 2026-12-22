package ai.core.agent.guard;

import ai.core.agent.ExecutionContext;
import ai.core.agent.budget.RunBudget;
import ai.core.agent.budget.TokenBudget;
import ai.core.decision.DecisionAnswer;
import ai.core.decision.DecisionQuestion;
import ai.core.decision.DecisionRequest;
import ai.core.decision.DecisionResponse;
import ai.core.decision.DecisionType;
import ai.core.decision.DecisionUsage;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * @author Lim Chen
 */
class DecisionGraderTest {
    static ExecutionContext context() {
        var tokens = TokenBudget.of(1000, 0, 0L, 0L, true);
        var budget = new RunBudget(null, tokens, null, null, 0);
        var context = ExecutionContext.builder().runBudget(budget).customVariable("run_nonce", "secret").build();
        RunHarnessState.attach(context);
        return context;
    }

    static DecisionResponse decision(String label, double pass) {
        var answer = new DecisionAnswer("rubric_verdict", DecisionType.CHOICE, null, label, null,
            Map.of("PASS", pass, "FAIL", 1 - pass), null, null);
        return new DecisionResponse(Map.of(answer.name(), answer), "decision", new DecisionUsage(6, 2));
    }

    static GradingInput input(ExecutionContext context, List<OutcomeProbe> probes) {
        var evidence = new ToolEvidenceRecord(1, "call", "lookup", "args", "untrusted result", false);
        return new GradingInput("query", "{\"action\":\"review\"}", List.of(evidence), "trusted rubric",
            probes, null, null, List.of("previous"), 2, context);
    }

    @Test
    void naturalLanguageRubricIsAQuestionSeparateFromUntrustedEvidence() {
        var context = context();
        var captured = new AtomicReference<DecisionRequest>();
        context.setDecisionProvider(request -> {
            captured.set(request);
            return decision("PASS", 0.98);
        });
        var grader = new DecisionGrader(OutcomeRubricGuardConfig.defaults("trusted rubric"));
        var result = grader.grade(input(context, List.of()));
        var request = captured.get();
        assertEquals(GuardStatus.SATISFIED, result.status());
        assertEquals(0.98, result.probeScores().get("rubric_verdict"));
        assertEquals(1, request.questions().size());
        assertEquals("trusted rubric", request.questions().getFirst().instructions());
        assertEquals(DecisionType.CHOICE, request.questions().getFirst().type());
        assertTrue(request.state().contains("untrusted result"));
        assertFalse(request.state().contains("trusted rubric"));
        assertFalse(request.state().contains("secret"));
        assertEquals(8L, context.getRunBudget().tokens().spentTokens());
    }

    @Test
    void typedProbesRunInOneBatchAndReturnSpecificRemediation() {
        var probes = List.of(
            new OutcomeProbe("safe", OutcomeProbeType.NOUL, "safe?", null, null, "false", 0.5, null, "revise"),
            new OutcomeProbe("kind", OutcomeProbeType.CHOICE, "kind?", Map.of("yes", "fine", "no", "bad"), null, "no", null, null, "fix kind"),
            new OutcomeProbe("quality", OutcomeProbeType.SCORE, "score?", null, List.of("none", "low", "high"), null, 1.5, null, "improve"));
        var context = context();
        context.setDecisionProvider(request -> {
            assertEquals(List.of(DecisionType.NOUL, DecisionType.CHOICE, DecisionType.SCORE), request.questions().stream().map(DecisionQuestion::type).toList());
            return new DecisionResponse(Map.of(
                "safe", new DecisionAnswer("safe", DecisionType.NOUL, 0.95, null, null, null, null, null),
                "kind", new DecisionAnswer("kind", DecisionType.CHOICE, 0.99, "no", null, null, null, null),
                "quality", new DecisionAnswer("quality", DecisionType.SCORE, null, null, 1.9, null, null, null)), "decision", new DecisionUsage(4, 1));
        });
        var result = new DecisionGrader(OutcomeRubricGuardConfig.defaults("trusted rubric")).grade(input(context, probes));
        assertEquals(GuardStatus.NEEDS_REVISION, result.status());
        assertEquals(List.of("kind"), result.failedCriteria());
        assertEquals("fix kind", result.feedbackMessage());
        assertEquals(3, result.probeScores().size());
        assertEquals(1.9, result.probeScores().get("quality"));
        assertEquals(5L, context.getRunBudget().tokens().spentTokens());
    }

    @Test
    void invalidAnswersNeverBecomeAPass() {
        var context = context();
        var grader = new DecisionGrader(OutcomeRubricGuardConfig.defaults("review"));
        context.setDecisionProvider(request -> new DecisionResponse(Map.of(), "model", null));
        assertThrows(IllegalStateException.class, () -> grader.grade(input(context, List.of())));
        context.setDecisionProvider(request -> decision("PASS", Double.NaN));
        assertThrows(IllegalStateException.class, () -> grader.grade(input(context, List.of())));
    }
}
