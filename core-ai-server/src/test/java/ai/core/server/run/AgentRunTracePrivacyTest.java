package ai.core.server.run;

import ai.core.llm.domain.Choice;
import ai.core.llm.domain.CompletionRequest;
import ai.core.llm.domain.CompletionResponse;
import ai.core.llm.domain.FinishReason;
import ai.core.llm.domain.Message;
import ai.core.llm.domain.RoleType;
import ai.core.llm.domain.Usage;
import ai.core.server.domain.AgentDefinition;
import ai.core.server.domain.AgentRun;
import ai.core.server.domain.TriggerType;
import ai.core.server.event.AgentRunLifecycleTransitions;
import ai.core.telemetry.AgentTracer;
import ai.core.telemetry.LLMTracer;
import ai.core.telemetry.TelemetryConfig;
import ai.core.telemetry.context.AgentTraceContext;
import ai.core.tool.ToolCallResult;
import core.framework.internal.log.LogManager;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.context.Context;
import io.opentelemetry.sdk.OpenTelemetrySdk;
import io.opentelemetry.sdk.trace.ReadWriteSpan;
import io.opentelemetry.sdk.trace.ReadableSpan;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.SpanProcessor;
import io.opentelemetry.sdk.trace.data.SpanData;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * @author Lim Chen
 */
class AgentRunTracePrivacyTest {
    private static final String PRIVATE_MARKER = "private-input-output-or-argument";
    private final Recorder recorder = new Recorder();
    private final AgentRun run = new AgentRun();
    private final AgentRunTracer root = new AgentRunTracer();

    @Test
    void idempotencyTagCorrelatesRetriesWithoutRevealingTheKeyOrLinkingTenants() {
        var receipts = new AgentRunIdempotencyService();
        receipts.store = new AgentRunIdempotencyServiceTest.Receipts();
        receipts.runs = mock(AgentRunStore.class);
        receipts.transitions = AgentRunLifecycleTransitions.withoutEvents(receipts.runs);
        receipts.counters = new RunHarnessCounters();
        var provider = SdkTracerProvider.builder().addSpanProcessor(recorder).build();
        try (var sdk = OpenTelemetrySdk.builder().setTracerProvider(provider).build()) {
            root.telemetryConfig = mock(TelemetryConfig.class);
            when(root.telemetryConfig.getOpenTelemetry()).thenReturn(sdk);
            root.agentRunStore = receipts.runs;
            var first = tagged(receipts, "one", "agent", "run-a");
            var retry = tagged(receipts, "one", "agent", "replay");
            var otherCaller = tagged(receipts, "two", "agent", "run-b");
            var otherAgent = tagged(receipts, "one", "different", "run-c");
            assertEquals(first, retry);
            assertNotEquals(first, otherCaller);
            assertNotEquals(first, otherAgent);
            assertTrue(first.matches("[a-f0-9]{64}"));
            assertEquals(3, recorder.spans.size());
            var attrs = recorder.spans.getFirst().getAttributes();
            assertEquals("run-a", attrs.get(AgentRunTracer.CORE_AI_RUN_ID));
            assertEquals(first, attrs.get(AttributeKey.stringKey("core_ai.idempotency_key_hash")));
            assertFalse(attrs.toString().contains(PRIVATE_MARKER));
        }
    }

    private String tagged(AgentRunIdempotencyService receipts, String caller, String agent, String id) {
        var candidate = new AgentRun();
        candidate.id = id;
        candidate.agentId = agent;
        candidate.userId = caller;
        var params = new RunParams(null, "task", TriggerType.MANUAL, caller, null, null, null, null, null);
        return new LogManager().run("call", id, log -> {
            var actual = receipts.submit(candidate, params, PRIVATE_MARKER, () -> root.runWithTrace(candidate, new AgentDefinition(),
                null, "agent.run", span -> candidate.id));
            receipts.completions.complete(actual);
            assertNull(candidate.idempotencyKey);
            assertEquals(candidate.requestKeyHash, log.context.get("idempotency_key_hash").getFirst());
            assertFalse(log.trace().contains(PRIVATE_MARKER));
            return candidate.requestKeyHash;
        });
    }

    @Test
    void headlessSpansKeepMetricsAndLinksWithoutPayloadsOrErrorMessages() {
        var provider = SdkTracerProvider.builder().addSpanProcessor(recorder).build();
        try (var sdk = OpenTelemetrySdk.builder().setTracerProvider(provider).build()) {
            root.telemetryConfig = mock(TelemetryConfig.class);
            when(root.telemetryConfig.getOpenTelemetry()).thenReturn(sdk);
            root.agentRunStore = mock(AgentRunStore.class);
            var agent = new AgentTracer(sdk, true);
            var model = new LLMTracer(sdk, true);
            run.id = "run-1";
            run.input = PRIVATE_MARKER;
            var turn = AgentTraceContext.builder().id("agent").name("check").input(PRIVATE_MARKER).output(PRIVATE_MARKER).build();
            var result = root.runWithTrace(run, new AgentDefinition(), null, "agent.run", span ->
                agent.traceAgentExecution(turn, () -> {
                    agent.traceToolCall("lookup", PRIVATE_MARKER, () -> ToolCallResult.hardFailed(PRIVATE_MARKER));
                    var request = CompletionRequest.of(List.of(Message.of(RoleType.USER, PRIVATE_MARKER)), null, 0.0, "model", "model-call");
                    var choice = Choice.of(FinishReason.STOP, Message.of(RoleType.ASSISTANT, PRIVATE_MARKER));
                    return model.traceLLMCompletion("test", request, () -> CompletionResponse.of(List.of(choice), new Usage(4, 3, 7)));
                }));
            assertEquals(PRIVATE_MARKER, result.choices.getFirst().message.content);
            assertEquals(4, recorder.spans.size());
            for (var span : recorder.spans) assertEquals(run.traceId, span.getTraceId());
            var generation = recorder.spans.stream().filter(s -> "model-call".equals(s.getName())).findFirst().orElseThrow();
            assertEquals(4L, generation.getAttributes().get(AttributeKey.longKey("gen_ai.usage.input_tokens")));
            assertThrows(IllegalStateException.class, () -> root.runWithTrace(run, new AgentDefinition(), null, "agent.run", span ->
                agent.traceToolCall("error", PRIVATE_MARKER, () -> {
                    throw new IllegalStateException(PRIVATE_MARKER);
                })));
            for (var span : recorder.spans) {
                assertFalse(span.getAttributes().toString().contains(PRIVATE_MARKER));
                assertFalse(span.getStatus().getDescription().contains(PRIVATE_MARKER));
                assertTrue(span.getEvents().isEmpty());
            }
            agent.traceAgentExecution(turn, () -> "regular");
            assertEquals(PRIVATE_MARKER, recorder.spans.getLast().getAttributes().get(AttributeKey.stringKey("gen_ai.prompt")));
        }
    }

    private static final class Recorder implements SpanProcessor {
        private final List<SpanData> spans = new ArrayList<>();

        @Override
        public void onStart(Context parent, ReadWriteSpan span) {
        }

        @Override
        public boolean isStartRequired() {
            return false;
        }

        @Override
        public void onEnd(ReadableSpan span) {
            spans.add(span.toSpanData());
        }

        @Override
        public boolean isEndRequired() {
            return true;
        }
    }
}
