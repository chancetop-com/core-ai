package ai.core.server.evaluation.simulator;

import ai.core.llm.LLMProvider;
import ai.core.llm.LLMProviderConfig;
import ai.core.llm.LLMProviders;
import ai.core.llm.domain.CaptionImageRequest;
import ai.core.llm.domain.CaptionImageResponse;
import ai.core.llm.domain.Choice;
import ai.core.llm.domain.CompletionRequest;
import ai.core.llm.domain.CompletionResponse;
import ai.core.llm.domain.EmbeddingRequest;
import ai.core.llm.domain.EmbeddingResponse;
import ai.core.llm.domain.FinishReason;
import ai.core.llm.domain.Message;
import ai.core.llm.domain.RerankingRequest;
import ai.core.llm.domain.RerankingResponse;
import ai.core.llm.domain.RoleType;
import ai.core.llm.domain.Usage;
import ai.core.llm.streaming.StreamingCallback;
import ai.core.server.apiuser.ApiUserQuotaService;
import ai.core.server.trace.service.ModelPricingService;
import org.junit.jupiter.api.Test;

import java.time.ZonedDateTime;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Queue;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Unit tests for {@link EvalUserSimulator} control signal parsing, retries, loop detection,
 * truncation protection, and usage accounting.
 *
 * @author stephen
 */
class EvalUserSimulatorTest {
    @Test
    void handlesGoalReachedAbortAndRequestConstraints() {
        var fake = new FakeLLMProvider();
        fake.enqueue(() -> response("Thank you! [GOAL_REACHED]: refund steps confirmed", 100, 20));
        fake.enqueue(() -> response("[ABORT]: agent refused to help", 120, 15));

        var pricing = mock(ModelPricingService.class);
        when(pricing.resolve(eq("sim-model"), any(), any(), any(), any(), any(), any(), any()))
            .thenReturn(new ModelPricingService.Price(0.0025, "EXACT", "sim-model", null, null));
        var quota = mock(ApiUserQuotaService.class);

        var simulator = createSimulator(fake, pricing, quota);
        var input = sampleInput(2, List.of(new SimulatorInput.TurnSummary(1, "I want a refund", "Please share order id")));

        var goal = simulator.nextTurn(input, ZonedDateTime.now().plusMinutes(5), "user-1");
        assertTrue(goal.isGoalReached());
        assertFalse(goal.isAbort());
        assertEquals("refund steps confirmed", goal.reason());
        assertEquals(1, goal.usages().size());
        assertEquals(100, goal.usages().getFirst().inputTokens);
        assertEquals(20, goal.usages().getFirst().outputTokens);
        assertEquals(0.0025, goal.usages().getFirst().costUsd, 1e-9);
        verify(quota).recordUsage("user-1", 100, 20);

        var captured = fake.capturedRequests.getFirst();
        assertNull(captured.tools);
        assertNull(captured.toolChoice);
        assertEquals(512, captured.maxCompletionTokens);
        assertEquals(2, captured.messages.size());
        assertEquals(RoleType.SYSTEM, captured.messages.get(0).role);
        assertEquals(RoleType.USER, captured.messages.get(1).role);

        var abort = simulator.nextTurn(input, ZonedDateTime.now().plusMinutes(5), "user-1");
        assertTrue(abort.isAbort());
        assertFalse(abort.isGoalReached());
        assertEquals("agent refused to help", abort.reason());
    }

    @Test
    void retriesOnConflictingSignalsAndEmptyResponsesAndAccumulatesAllUsage() {
        var fake = new FakeLLMProvider();
        fake.enqueue(() -> response("", 50, 5));
        fake.enqueue(() -> response("[GOAL_REACHED] and [ABORT]", 60, 8));
        fake.enqueue(() -> response("My order id is ORD-2026.", 70, 12));

        var simulator = createSimulator(fake, null, null);
        var input = sampleInput(2, List.of(new SimulatorInput.TurnSummary(1, "Refund please", "Order id?")));

        var decision = simulator.nextTurn(input, ZonedDateTime.now().plusMinutes(5), "user-1");
        assertEquals(SimulatorDecision.Kind.MESSAGE, decision.kind());
        assertEquals("My order id is ORD-2026.", decision.message());
        assertEquals(3, decision.usages().size());
        assertEquals(50, decision.usages().get(0).inputTokens);
        assertEquals(60, decision.usages().get(1).inputTokens);
        assertEquals(70, decision.usages().get(2).inputTokens);
    }

    @Test
    void failsWithSimulatorErrorWhenRetriesExhaustedOrDeadlineTooClose() {
        var fake = new FakeLLMProvider();
        fake.enqueue(() -> response("   ", 40, 2));
        fake.enqueue(() -> response("[GOAL_REACHED] [ABORT]", 45, 3));
        fake.enqueue(() -> {
            throw new RuntimeException("HTTP 503 service unavailable");
        });

        var simulator = createSimulator(fake, null, null);
        var input = sampleInput(2, List.of(new SimulatorInput.TurnSummary(1, "Hi", "Hello")));

        var error = assertThrows(EvalSimulatorException.class,
            () -> simulator.nextTurn(input, ZonedDateTime.now().plusMinutes(5), "user-1"));
        assertEquals(EvalUserSimulator.REASON_SIMULATOR_ERROR, error.reasonCode);
        assertEquals(2, error.accumulatedUsages().size());

        var nearDeadlineFake = new FakeLLMProvider();
        nearDeadlineFake.enqueue(() -> response("", 30, 1));
        nearDeadlineFake.enqueue(() -> response("Should not reach retry", 30, 1));
        var nearDeadlineSim = createSimulator(nearDeadlineFake, null, null);

        var deadlineErr = assertThrows(EvalSimulatorException.class,
            () -> nearDeadlineSim.nextTurn(input, ZonedDateTime.now().plusSeconds(2), "user-1"));
        assertEquals(EvalUserSimulator.REASON_SIMULATOR_ERROR, deadlineErr.reasonCode);
        assertEquals(1, nearDeadlineFake.capturedRequests.size());
    }

    @Test
    void detectsSelfLoopOnConsecutiveNormalizedUserMessages() {
        var fake = new FakeLLMProvider();
        fake.enqueue(() -> response("  ORDER   ID   is   ORD-1  ", 90, 10));

        var simulator = createSimulator(fake, null, null);
        var history = List.of(
            new SimulatorInput.TurnSummary(1, "Want refund", "Order id?"),
            new SimulatorInput.TurnSummary(2, "order id is ord-1", "Please repeat")
        );
        var input = sampleInput(3, history);

        var error = assertThrows(EvalSimulatorException.class,
            () -> simulator.nextTurn(input, ZonedDateTime.now().plusMinutes(5), "user-1"));
        assertEquals(EvalUserSimulator.REASON_SIMULATOR_LOOP, error.reasonCode);
        assertEquals(1, error.accumulatedUsages().size());
        assertEquals(90, error.accumulatedUsages().getFirst().inputTokens);
    }

    @Test
    void truncatesOverlongMessagesAndCompactsOversizedHistory() {
        var longOutput = "A".repeat(4500);
        var parsed = EvalUserSimulator.parseResponse(longOutput);
        assertEquals(4000, parsed.message().length());

        var history = new ArrayList<SimulatorInput.TurnSummary>();
        for (int i = 1; i <= 10; i++) {
            history.add(new SimulatorInput.TurnSummary(i, "User turn " + i, "R".repeat(5000)));
        }
        var formatted = EvalUserSimulator.formatHistory(history);
        assertTrue(formatted.length() <= 24000);
        assertTrue(formatted.contains("[Turn 1 - User]"));
        assertTrue(formatted.contains("[... earlier turns omitted ...]"));
        assertTrue(formatted.contains("[Turn 10 - User]"));
    }

    private EvalUserSimulator createSimulator(FakeLLMProvider fake, ModelPricingService pricing, ApiUserQuotaService quota) {
        var providers = new LLMProviders();
        providers.addProvider("fake-sim", fake);
        providers.setDefaultProviderId("fake-sim");
        var simulator = new EvalUserSimulator();
        simulator.setLlmProviders(providers);
        simulator.setModelPricingService(pricing);
        simulator.setApiUserQuotaService(quota);
        simulator.setSleeper(ms -> {
        });
        return simulator;
    }

    private SimulatorInput sampleInput(int nextTurn, List<SimulatorInput.TurnSummary> history) {
        return new SimulatorInput("Want refund", "Ask for refund and provide ORD-2026", "Direct user",
            5, nextTurn, history, "sim-model", 0.3);
    }

    private CompletionResponse response(String text, int inputTokens, int outputTokens) {
        var choice = Choice.of(FinishReason.STOP, Message.of(RoleType.ASSISTANT, text));
        var usage = new Usage(inputTokens, outputTokens, inputTokens + outputTokens);
        var res = CompletionResponse.of(List.of(choice), usage);
        res.model = "sim-model-upstream";
        return res;
    }

    private static final class FakeLLMProvider extends LLMProvider {
        private final Queue<Supplier<CompletionResponse>> responses = new ArrayDeque<>();
        private final List<CompletionRequest> capturedRequests = new ArrayList<>();

        FakeLLMProvider() {
            super(new LLMProviderConfig("sim-model", 0.3, null));
        }

        void enqueue(Supplier<CompletionResponse> supplier) {
            responses.add(supplier);
        }

        @Override
        protected CompletionResponse doCompletion(CompletionRequest request) {
            return handle(request);
        }

        @Override
        protected CompletionResponse doCompletionStream(CompletionRequest request, StreamingCallback callback) {
            return handle(request);
        }

        private CompletionResponse handle(CompletionRequest request) {
            capturedRequests.add(request);
            var next = responses.poll();
            if (next == null) throw new IllegalStateException("no fake response queued");
            return next.get();
        }

        @Override
        public EmbeddingResponse embeddings(EmbeddingRequest request) {
            throw new UnsupportedOperationException();
        }

        @Override
        public RerankingResponse rerankings(RerankingRequest request) {
            throw new UnsupportedOperationException();
        }

        @Override
        public CaptionImageResponse captionImage(CaptionImageRequest request) {
            throw new UnsupportedOperationException();
        }

        @Override
        public String name() {
            return "fake";
        }
    }
}
