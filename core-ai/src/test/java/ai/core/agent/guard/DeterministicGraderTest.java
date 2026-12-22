package ai.core.agent.guard;

import ai.core.agent.ExecutionContext;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * @author Lim Chen
 */
class DeterministicGraderTest {
    private final ExecutionContext context = ExecutionContext.empty();
    private final OutcomeGrader grader = new DeterministicGrader();

    @Test
    void verifiesSchemaAndSuccessfulEvidenceWithoutModelProviders() {
        var evidence = new ToolEvidenceRecord(1, "id", "lookup", "summary", "raw", false);
        var result = grader.grade(input("{\"value\":1}", List.of(evidence)));
        assertNull(context.getLlmProvider());
        assertNull(context.getDecisionProvider());
        assertEquals(GuardStatus.SATISFIED, result.status());
        assertTrue(result.schemaValid());
        assertTrue(result.failedCriteria().isEmpty());
        assertFalse(result.llmFallbackTriggered());
    }

    @Test
    void failedOrMissingCallsNeverCountAsEvidence() {
        var missing = grader.grade(input("{}", List.of()));
        assertEquals(GuardStatus.NEEDS_REVISION, missing.status());
        assertFalse(missing.schemaValid());
        assertTrue(missing.feedbackMessage().contains("$.value"));
        assertTrue(missing.feedbackMessage().contains("lookup"));
        var failed = new ToolEvidenceRecord(1, "id", "lookup", "summary", "error", true);
        var result = grader.grade(input("{\"value\":1}", List.of(failed)));
        assertEquals(GuardStatus.NEEDS_REVISION, result.status());
        assertTrue(result.schemaValid());
        assertFalse(result.llmFallbackTriggered());
    }

    @Test
    void customGraderReceivesRawSnapshotAndOptionalSchemaIsDistinctFromAValidationPass() {
        var records = new ArrayList<ToolEvidenceRecord>();
        var raw = "evidence".repeat(10_000);
        records.add(new ToolEvidenceRecord(2, "id", "lookup", "summary", raw, false));
        var input = new GradingInput("task", "draft", records, "criterion", null, null, null, List.of("prior"), 2, context);
        records.clear();
        OutcomeGrader custom = data -> {
            assertEquals(raw, data.runToolResults().getFirst().rawResult());
            assertEquals(List.of("prior"), data.priorFailedCriteria());
            assertEquals(2, data.iterationIndex());
            assertThrows(UnsupportedOperationException.class, () -> data.runToolResults().clear());
            return grader.grade(data);
        };
        var result = custom.grade(input);
        assertEquals(GuardStatus.SATISFIED, result.status());
        assertNull(result.schemaValid());
    }

    private GradingInput input(String candidate, List<ToolEvidenceRecord> calls) {
        return new GradingInput("task", candidate, calls, "criterion", List.of(),
            "{\"type\":\"object\",\"required\":[\"value\"]}", List.of("lookup"), List.of(), 1, context);
    }
}
