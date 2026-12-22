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
import ai.core.telemetry.AgentTracer;
import ai.core.telemetry.LLMTracer;
import ai.core.telemetry.TelemetryConfig;
import ai.core.telemetry.context.AgentTraceContext;
import ai.core.tool.ToolCallResult;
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
