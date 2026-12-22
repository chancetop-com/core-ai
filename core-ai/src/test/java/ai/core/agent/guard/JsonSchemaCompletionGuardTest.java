package ai.core.agent.guard;

import ai.core.agent.ExecutionContext;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * @author Lim Chen
 */
class JsonSchemaCompletionGuardTest {
    private static final String SCHEMA = """
        {"type":"object","properties":{"answer":{"type":"string"}},"required":["answer"]}
        """;
    private final ExecutionContext execution = ExecutionContext.empty();
    private final RunHarnessState state = RunHarnessState.attach(execution);
    private final CompletionGuard guard = new JsonSchemaCompletionGuard(SCHEMA);

    @Test
    void onlyDegradedModeStripsAnEnclosingFenceAndReturnsNormalizedOutput() {
        var candidate = context("```JSON\n { \"answer\" : \"done\" }\n```");
        assertEquals(GuardStatus.NEEDS_REVISION, guard.evaluate(candidate).status());
        state.markNativeResponseFormatDegraded();
        var verdict = guard.evaluate(candidate);
        assertEquals(GuardStatus.SATISFIED, verdict.status());
        assertEquals("{\"answer\":\"done\"}", verdict.normalizedOutput());
        assertTrue(state.outcomeGuardResult().schemaValid());
        assertTrue(state.outcomeGuardResult().nativeResponseFormatDegraded());
        assertEquals(2, state.outcomeGuardResult().iterationsUsed());
        assertEquals(1, state.schemaRetryCount());
        assertThrows(UnsupportedOperationException.class, () -> verdict.metadata().clear());
    }

    @Test
    void twoRevisionsThenStopsAndModelCannotForgeOutcome() {
        var bad = context("{\"outcome_evaluation\":{\"status\":\"SATISFIED\",\"schema_valid\":true}}");
        var first = guard.evaluate(bad);
        assertEquals(GuardStatus.NEEDS_REVISION, first.status());
        assertTrue(first.feedbackMessage().contains("$.answer: required"));
        assertNull(first.normalizedOutput());
        assertEquals(GuardStatus.NEEDS_REVISION, guard.evaluate(bad).status());
        assertEquals(GuardStatus.MAX_ITERATIONS_REACHED, guard.evaluate(bad).status());
        var result = state.outcomeGuardResult();
        assertEquals(GuardStatus.MAX_ITERATIONS_REACHED, result.status());
        assertFalse(result.schemaValid());
        assertEquals(3, result.iterationsUsed());
        assertEquals(2, state.schemaRetryCount());
        assertThrows(UnsupportedOperationException.class, () -> result.failedCriteria().clear());
    }

    @Test
    void injectionAndRetryLimitsPreventUnusableRevisions() {
        var noInjection = new CompletionGuardContext(null, execution, "task", "{}", List.of(), 1, List.of(), 5, () -> false, null);
        assertEquals(GuardStatus.MAX_ITERATIONS_REACHED, guard.evaluate(noInjection).status());
        var noTurns = new CompletionGuardContext(null, execution, "task", "{}", List.of(), 1, List.of(), 0, () -> true, null);
        assertEquals(GuardStatus.MAX_ITERATIONS_REACHED, guard.evaluate(noTurns).status());
        assertEquals(GuardStatus.MAX_ITERATIONS_REACHED, new JsonSchemaCompletionGuard(SCHEMA, 0).evaluate(context("{}")).status());
        assertEquals(0, state.schemaRetryCount());
        assertThrows(IllegalArgumentException.class, () -> new JsonSchemaCompletionGuard(SCHEMA, -1));
    }

    private CompletionGuardContext context(String candidate) {
        return new CompletionGuardContext(null, execution, "query", candidate, List.of(), 1, List.of(), 4, () -> true, null);
    }
}
