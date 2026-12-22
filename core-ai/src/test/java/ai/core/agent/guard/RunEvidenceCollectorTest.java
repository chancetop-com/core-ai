package ai.core.agent.guard;

import ai.core.agent.ExecutionContext;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * @author Lim Chen
 */
class RunEvidenceCollectorTest {
    @Test
    void concurrentToolsRetainOriginalInputAndAccumulateAllTimings() throws Exception {
        var context = ExecutionContext.empty();
        var state = RunHarnessState.attach(context);
        state.evidenceCollector().beginRun("original query");
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var writes = IntStream.range(0, 100).mapToObj(index -> executor.submit(() -> {
                var attached = RunHarnessState.of(context);
                attached.evidenceCollector().recordToolResult(new ToolEvidenceRecord(1, "id-" + index, "lookup", "key", "raw-" + index, false));
                attached.stageTimings().addMcpMs(2);
                attached.stageTimings().addDecisionMs(1);
                attached.stageTimings().addLlmMs(3);
                attached.stageTimings().addOutcomeGradeMs(4);
            })).toList();
            for (var write : writes) write.get();
        }
        var snapshot = state.evidenceCollector().snapshot();
        assertEquals(100, snapshot.stream().map(ToolEvidenceRecord::toolCallId).distinct().count());
        assertEquals("original query", state.evidenceCollector().taskInput());
        assertEquals(200, state.stageTimings().mcpMs());
        assertEquals(100, state.stageTimings().decisionMs());
        assertEquals(300, state.stageTimings().llmMs());
        assertEquals(400, state.stageTimings().outcomeGradeMs());
        assertThrows(UnsupportedOperationException.class, snapshot::clear);
        state.evidenceCollector().beginRun("next");
        assertTrue(state.evidenceCollector().snapshot().isEmpty());
        assertEquals(100, snapshot.size());
    }

    @Test
    void stateIsPrivateToTheRunEvenWhenAChildCopiesTheVariables() {
        var parent = ExecutionContext.empty();
        var original = RunHarnessState.attach(parent);
        original.setDecideFailClosed(true);
        original.markNativeResponseFormatDegraded();
        assertSame(original, parent.getCustomVariables().get(ExecutionContext.INTERNAL_VARIABLE_PREFIX + "run_harness_state"));
        assertTrue(RunHarnessState.isDecideFailClosed(parent));
        var child = ExecutionContext.builder().customVariables(parent.getCustomVariables()).build();
        assertNull(RunHarnessState.of(child));
        assertFalse(RunHarnessState.isDecideFailClosed(child));
        assertNotSame(original, RunHarnessState.attach(child));
        assertSame(original, RunHarnessState.of(parent));
        var next = RunHarnessState.attach(parent);
        assertNotSame(original, next);
        assertFalse(next.nativeResponseFormatDegraded());
        assertFalse(RunHarnessState.isDecideFailClosed(parent));
        assertFalse(RunHarnessState.isDecideFailClosed(null));
        assertNull(next.outcomeGuardResult());
    }

    @Test
    void guardResultAndProbeCopyMutableInputs() {
        var scores = new HashMap<>(Map.of("criterion", 0.85));
        var result = new OutcomeGuardResult(GuardStatus.SATISFIED, Boolean.TRUE, false, false, 1, GraderMode.DECISION_ONLY,
            scores, List.of(), false, null);
        scores.clear();
        assertEquals(0.85, result.probeScores().get("criterion"));
        assertThrows(UnsupportedOperationException.class, () -> result.probeScores().clear());
        var criteria = new HashMap<>(Map.of("pass", "meets requirements"));
        var probe = new OutcomeProbe("sample", OutcomeProbeType.CHOICE, "check", criteria, null, "fail", null, null, null);
        criteria.clear();
        assertEquals("meets requirements", probe.criteria().get("pass"));
        assertThrows(UnsupportedOperationException.class, () -> probe.criteria().clear());
    }
}
