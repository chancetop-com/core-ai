package ai.core.agent.guard;

import ai.core.llm.providers.MockLLMProvider;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * @author Lim Chen
 */
class TieredOutcomeGraderTest {
    static OutcomeRubricGuardConfig config(GraderMode mode, OnGraderError policy, List<String> triggers, int quota) {
        return new OutcomeRubricGuardConfig("review", null, null, null, mode, null, null, null, "judge", null, policy, triggers,
            new GraderEnvelopeConfig(quota, null, null));
    }

    @Test
    void rejectsMissingEvidenceAndBrokenSchemaWithoutCallingProviders() {
        var context = DecisionGraderTest.context();
        context.setDecisionProvider(request -> {
            throw new AssertionError("Unexpected decision call");
        });
        var input = new GradingInput("task", "{}", null, "review", null, "{\"required\":[\"value\"]}", List.of("lookup"), null, 1, context);
        var result = new TieredOutcomeGrader(OutcomeRubricGuardConfig.defaults("review")).grade(input);
        assertEquals(GuardStatus.NEEDS_REVISION, result.status());
        assertFalse(result.schemaValid());
        assertEquals(2, result.failedCriteria().size());
        assertEquals(0, context.getRunBudget().tokens().spentTokens());
    }

    @Test
    void highConfidencePassDoesNotInvokeTheJudge() {
        var context = DecisionGraderTest.context();
        var provider = new MockLLMProvider();
        context.setLlmProvider(provider);
        context.setDecisionProvider(request -> DecisionGraderTest.decision("PASS", 0.95));
        var result = new TieredOutcomeGrader(OutcomeRubricGuardConfig.defaults("review")).grade(DecisionGraderTest.input(context, List.of()));
        assertEquals(GuardStatus.SATISFIED, result.status());
        assertFalse(result.llmFallbackTriggered());
        assertEquals(0, provider.getCallCount());
        assertEquals(8, context.getRunBudget().tokens().spentTokens());
    }

    @Test
    void escalatesFailuresUncertaintyJsonPathsAndTruncatedEvidence() {
        var normal = OutcomeRubricGuardConfig.defaults("review");
        assertTrue(grade(normal, "FAIL", 0.01).llmFallbackTriggered());
        assertTrue(grade(normal, "PASS", 0.55).llmFallbackTriggered());
        var byPath = config(null, null, List.of("$.action==review"), 1000);
        var result = grade(byPath, "PASS", 0.9);
        assertTrue(result.llmFallbackTriggered());
        assertEquals(Map.of("rubric_verdict", 0.9), result.probeScores());
        assertEquals(GuardStatus.NEEDS_REVISION, result.status());
        assertEquals(List.of("detail"), result.failedCriteria());
        var truncated = grade(config(null, null, null, 3), "PASS", 0.95);
        assertTrue(truncated.evidenceTruncated());
        assertTrue(truncated.llmFallbackTriggered());
        assertFalse(grade(config(null, OnGraderError.FAIL_OPEN, null, 3), "PASS", 0.95).llmFallbackTriggered());
    }

    @Test
    void decisionOnlyDoesNotUseALanguageModelAndNeverPassesMandatoryEscalation() {
        var result = grade(config(GraderMode.DECISION_ONLY, null, null, 100), "FAIL", 0.01);
        assertFalse(result.llmFallbackTriggered());
        assertEquals(GuardStatus.NEEDS_REVISION, result.status());
        var unsafe = grade(config(GraderMode.DECISION_ONLY, null, null, 1), "PASS", 0.99);
        assertEquals(GuardStatus.GRADER_ERROR, unsafe.status());
    }

    @Test
    void llmOnlyWorksWithoutAnyDecisionProvider() {
        var context = DecisionGraderTest.context();
        assertNull(context.getDecisionProvider());
        var llm = new MockLLMProvider();
        llm.addResponse(LlmJudgeGraderTest.response(LlmJudgeGraderTest.PASS));
        context.setLlmProvider(llm);
        var config = config(GraderMode.LLM_ONLY, null, null, 100);
        var result = new TieredOutcomeGrader(config).grade(DecisionGraderTest.input(context, List.of()));
        assertEquals(GuardStatus.SATISFIED, result.status());
        assertEquals(1, llm.getCallCount());
        assertFalse(result.llmFallbackTriggered());
        assertEquals(12, context.getRunBudget().tokens().spentTokens());
    }

    private GradingResult grade(OutcomeRubricGuardConfig config, String label, double probability) {
        var context = DecisionGraderTest.context();
        context.setDecisionProvider(request -> DecisionGraderTest.decision(label, probability));
        var llm = new MockLLMProvider();
        llm.addResponse(LlmJudgeGraderTest.response(LlmJudgeGraderTest.FAIL));
        context.setLlmProvider(llm);
        var result = new TieredOutcomeGrader(config).grade(DecisionGraderTest.input(context, List.of()));
        assertEquals(result.llmFallbackTriggered() ? 20 : 8, context.getRunBudget().tokens().spentTokens());
        return result;
    }
}
