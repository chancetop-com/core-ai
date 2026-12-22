package ai.core.agent;

import ai.core.agent.budget.RunBudget;
import ai.core.agent.budget.TokenBudget;
import ai.core.agent.guard.RunHarnessState;
import ai.core.agent.guard.ToolEvidenceRecord;
import ai.core.agent.lifecycle.AbstractLifecycle;
import ai.core.context.Compression;
import ai.core.context.CompressionConfig;
import ai.core.context.CompressionLifecycle;
import ai.core.llm.domain.FunctionCall;
import ai.core.llm.providers.MockLLMProvider;
import ai.core.sandbox.Sandbox;
import ai.core.tool.ToolCall;
import ai.core.tool.ToolCallResult;
import ai.core.tool.ToolExecutor;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.Executors;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

/**
 * @author Lim Chen
 */
class ToolExecutorEvidenceCaptureTest {
    private static final String RAW = "original value ".repeat(3000);
    private final ToolCall lookup = new ToolCall("lookup", "Read values", List.of()) {
        @Override
        public ToolCallResult execute(String arguments) {
            return ToolCallResult.completed(RAW);
        }
    };

    @Test
    void beforeLifecycleCompression() {
        var sandbox = mock(Sandbox.class);
        var context = ExecutionContext.builder().sandbox(sandbox).build();
        var state = RunHarnessState.attach(context);
        var compression = new Compression(new CompressionConfig(Boolean.TRUE, null, null, null, 1000, null), new MockLLMProvider(), "model");
        var executor = new ToolExecutor(List.of(new CompressionLifecycle(compression)), null, status -> { }, () -> null);
        var result = executor.execute(lookup, call("id"), context);
        assertTrue(result.getResult().contains("[Tool result truncated]"));
        var snapshot = state.evidenceCollector().snapshot().getFirst();
        assertEquals(RAW, snapshot.rawResult());
        assertFalse(snapshot.argsSummary().contains("sensitive"));
        assertFalse(snapshot.failed());
    }

    @Test
    void evidenceIdentityFollowsActualPayloadIncludingLifecycleChangesAndExplicitNulls() {
        var context = ExecutionContext.empty();
        var state = RunHarnessState.attach(context);
        var echo = new ToolCall("echo", "Echo arguments", List.of()) {
            @Override
            public ToolCallResult execute(String arguments) {
                return ToolCallResult.completed(arguments);
            }
        };
        var hook = new AbstractLifecycle() {
            @Override
            public void beforeTool(FunctionCall functionCall, ExecutionContext executionContext) {
                functionCall.function.arguments = "{\"key\":\"actual\"}";
            }
        };
        var executor = new ToolExecutor(List.of(hook), null, status -> { }, () -> null);
        executor.execute(echo, FunctionCall.of("rewritten", "function", "echo", "{\"key\":\"initial\"}"), context);
        executor.executeWithoutLifecycle(echo, FunctionCall.of("same", "function", "echo", "{\"key\":\"actual\"}"), context);
        executor.executeWithoutLifecycle(echo, FunctionCall.of("null", "function", "echo", "{\"key\":\"actual\",\"filter\":null}"), context);
        executor.executeWithoutLifecycle(echo, FunctionCall.of("reordered", "function", "echo", "{\"filter\":null,\"key\":\"actual\"}"), context);
        var calls = state.evidenceCollector().snapshot();
        assertEquals(4, calls.size());
        assertEquals("{\"key\":\"actual\"}", calls.getFirst().rawResult());
        assertEquals(calls.getFirst().rawResult(), calls.get(1).rawResult());
        assertEquals(calls.getFirst().argsSummary(), calls.get(1).argsSummary());
        assertTrue(calls.get(2).rawResult().contains("\"filter\":null"));
        assertNotEquals(calls.get(1).argsSummary(), calls.get(2).argsSummary());
        assertEquals(calls.get(2).argsSummary(), calls.getLast().argsSummary());
    }

    @Test
    void beforeBudgetSpillInParallel() throws Exception {
        var budget = new RunBudget(null, TokenBudget.of(100_000, 0, null, null, true), null, null, 5);
        var context = ExecutionContext.builder().sandbox(mock(Sandbox.class)).runBudget(budget).build();
        var state = RunHarnessState.attach(context);
        state.evidenceCollector().beginRun("original");
        var executor = new ToolExecutor(List.of(), null, status -> { }, () -> null);
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var pending = IntStream.range(0, 8).mapToObj(i -> pool.submit(() -> executor.execute(lookup, call("id-" + i), context))).toList();
            for (var task : pending) {
                var result = task.get();
                assertEquals(Boolean.TRUE, result.getStats().get("budget.tool.auto_saved"));
                assertNotEquals(RAW, result.getResult());
            }
        }
        var results = state.evidenceCollector().snapshot();
        assertEquals(8, results.stream().map(ToolEvidenceRecord::toolCallId).distinct().count());
        assertEquals(1, results.stream().map(ToolEvidenceRecord::argsSummary).distinct().count());
        assertTrue(results.stream().allMatch(record -> RAW.equals(record.rawResult())));
        assertEquals("original", state.evidenceCollector().taskInput());
    }

    private FunctionCall call(String id) {
        return FunctionCall.of(id, "function", "lookup", "{\"arg\":\"sensitive\"}");
    }
}
