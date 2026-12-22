package ai.core.agent.guard;

import ai.core.agent.CancellationToken;
import ai.core.agent.ExecutionContext;
import ai.core.llm.domain.Usage;
import ai.core.llm.providers.MockLLMProvider;
import ai.core.telemetry.AgentTracer;
import ai.core.telemetry.RecordingSpanProcessor;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.sdk.OpenTelemetrySdk;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * @author Lim Chen
 */
class OutcomeRubricGuardTest {
    private final ExecutionContext context = DecisionGraderTest.context();
    private final RunHarnessState state = RunHarnessState.of(context);

    @Test
    void rejectsInvalidBounds() {
        assertThrows(IllegalArgumentException.class, () -> OutcomeRubricGuardConfig.defaults(" "));
        assertThrows(IllegalArgumentException.class, () -> new OutcomeRubricGuardConfig("ok", null, null, null, null, 0.5, 0.5,
            null, null, 1, null, null, null));
        assertThrows(IllegalArgumentException.class, () -> new OutcomeRubricGuardConfig("ok", null, null, null, null, null, null,
            null, null, 6, null, null, null));
    }

    @Test
    void failClosedAndFailOpenAreDistinctAndDoNotLeakProviderErrors() {
        context.setDecisionProvider(request -> {
            throw new IllegalStateException("sensitive data");
        });
        var guard = new OutcomeRubricGuard(OutcomeRubricGuardConfig.defaults("review"));
        assertEquals(GuardStatus.GRADER_ERROR, guard.evaluate(turn(1)).status());
        assertFalse(state.outcomeGuardResult().errorMessage().contains("sensitive data"));
        assertFalse(state.outcomeGuardResult().graderDegraded());
        var open = new OutcomeRubricGuard(TieredOutcomeGraderTest.config(null, OnGraderError.FAIL_OPEN, null, 100));
        assertEquals(GuardStatus.SATISFIED, open.evaluate(turn(1)).status());
        assertTrue(state.outcomeGuardResult().graderDegraded());
    }

    @Test
    void invalidOrUnavailableJudgeStopsTheRun() {
        var provider = new MockLLMProvider();
        provider.addError(new IllegalStateException("timeout"));
        provider.addResponse(LlmJudgeGraderTest.response("not a verdict"));
        context.setLlmProvider(provider);
        var guard = new OutcomeRubricGuard(TieredOutcomeGraderTest.config(GraderMode.LLM_ONLY, null, null, 100));
        assertEquals(GuardStatus.GRADER_ERROR, guard.evaluate(turn(1)).status());
        assertEquals(GuardStatus.GRADER_ERROR, guard.evaluate(turn(1)).status());
        assertEquals(GuardStatus.GRADER_ERROR, state.outcomeGuardResult().status());
    }

    @Test
    void judgeCanReviseAndThenSatisfyOrExhaustIterations() {
        var provider = new MockLLMProvider();
        provider.addResponses(LlmJudgeGraderTest.response(LlmJudgeGraderTest.FAIL), LlmJudgeGraderTest.response(LlmJudgeGraderTest.PASS),
            LlmJudgeGraderTest.response(LlmJudgeGraderTest.FAIL));
        context.setLlmProvider(provider);
        var guard = new OutcomeRubricGuard(TieredOutcomeGraderTest.config(GraderMode.LLM_ONLY, null, null, 100));
        var first = guard.evaluate(turn(1));
        assertEquals(GuardStatus.NEEDS_REVISION, first.status());
        assertEquals("add detail", first.feedbackMessage());
        assertEquals(GuardStatus.SATISFIED, guard.evaluate(turn(2)).status());
        assertEquals(2, state.outcomeGuardResult().iterationsUsed());
        assertEquals(GuardStatus.MAX_ITERATIONS_REACHED, guard.evaluate(turn(2)).status());
        assertEquals(List.of("detail"), state.outcomeGuardResult().failedCriteria());
        assertEquals(GuardStatus.MAX_ITERATIONS_REACHED, guard.evaluate(turn(3)).status());
        assertEquals(3, provider.getCallCount());
    }

    @Test
    void checksBudgetCancellationAndInjectionBeforeAnotherRound() {
        var guard = new OutcomeRubricGuard(OutcomeRubricGuardConfig.defaults("review"), input -> {
            throw new AssertionError("must not call a grader");
        });
        var token = CancellationToken.create();
        context.setCancellationToken(token);
        token.cancel();
        assertEquals(GuardStatus.MAX_ITERATIONS_REACHED, guard.evaluate(turn(1)).status());
        context.setCancellationToken(CancellationToken.create());
        context.getRunBudget().recordExternalUsage("sample", "model", new Usage(1000, 1, 1001));
        assertEquals(GuardStatus.MAX_ITERATIONS_REACHED, guard.evaluate(turn(1)).status());
    }

    @Test
    void spanReportsAllTenAttributesAndNoPayload() {
        var spans = new RecordingSpanProcessor();
        try (var sdk = OpenTelemetrySdk.builder().setTracerProvider(SdkTracerProvider.builder().addSpanProcessor(spans).build()).build()) {
            var config = OutcomeRubricGuardConfig.defaults("private rubric");
            var guard = new OutcomeRubricGuard(config, new TieredOutcomeGrader(config), new AgentTracer(sdk, true));
            state.markNativeResponseFormatDegraded();
            context.setDecisionProvider(request -> DecisionGraderTest.decision("PASS", 0.92));
            assertEquals(GuardStatus.SATISFIED, guard.evaluate(turn(1)).status());
            var attrs = spans.find("agent.outcome_rubric_guard").orElseThrow().getAttributes();
            assertEquals(Set.of("guard.status", "guard.iteration", "guard.grader_mode", "guard.schema_valid", "guard.native_format_degraded",
                "guard.evidence_truncated", "guard.probe_count", "guard.llm_fallback_triggered", "guard.on_error_policy", "guard.duration_ms"),
                attrs.asMap().keySet().stream().map(AttributeKey::getKey).collect(Collectors.toSet()));
            assertEquals("SATISFIED", attrs.get(AttributeKey.stringKey("guard.status")));
            assertEquals(Boolean.TRUE, attrs.get(AttributeKey.booleanKey("guard.native_format_degraded")));
            assertEquals(state.stageTimings().outcomeGradeMs(), attrs.get(AttributeKey.longKey("guard.duration_ms")));
            assertFalse(attrs.toString().contains("private"));
            assertNull(state.outcomeGuardResult().schemaValid());
        }
    }

    private CompletionGuardContext turn(int number) {
        return new CompletionGuardContext(null, context, "private input", "private draft", List.of(), number,
            number == 1 ? List.of() : List.of("detail"), 5, () -> true, context.getRunBudget());
    }
}
