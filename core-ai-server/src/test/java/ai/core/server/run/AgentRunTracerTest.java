package ai.core.server.run;

import ai.core.llm.domain.Choice;
import ai.core.llm.domain.CompletionRequest;
import ai.core.llm.domain.CompletionResponse;
import ai.core.llm.domain.FinishReason;
import ai.core.llm.domain.Message;
import ai.core.llm.domain.RoleType;
import ai.core.llm.domain.Usage;
import ai.core.server.domain.AgentDefinition;
import ai.core.telemetry.LLMTracer;
import ai.core.telemetry.TelemetryConfig;
import io.opentelemetry.api.trace.StatusCode;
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
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * @author stephen
 */
class AgentRunTracerTest {
    private static final String PRIVATE_MARKER = "private-input";
    private static final String SPAN_NAME = "llm_call.call";

    private final Recorder recorder = new Recorder();
    private final AgentRunTracer tracer = new AgentRunTracer();

    @Test
    void directLlmCallSpanCarriesEntryIdentityAndParentsTheLlmSpan() {
        var provider = SdkTracerProvider.builder().addSpanProcessor(recorder).build();
        try (var sdk = OpenTelemetrySdk.builder().setTracerProvider(provider).build()) {
            useOpenTelemetry(sdk);
            var definition = definition();
            var model = new LLMTracer(sdk, true);
            var request = CompletionRequest.of(List.of(Message.of(RoleType.USER, PRIVATE_MARKER)), null, 0.1, "deepseek-flash", null);

            var response = tracer.runDirectLLMCallWithTrace("api", "fbradmin@chancetop.com", definition, span ->
                model.traceLLMCompletion("gateway", request,
                    () -> CompletionResponse.of(List.of(Choice.of(FinishReason.STOP, Message.of(RoleType.ASSISTANT, "ok"))), new Usage(1, 1, 2))));

            assertEquals("ok", response.choices.getFirst().message.content);
            assertEquals(2, recorder.spans.size());
            var root = span(SPAN_NAME);
            assertFalse(root.getParentSpanContext().isValid());
            var attrs = root.getAttributes();
            assertEquals("agent", attrs.get(AgentRunTracer.LANGFUSE_OBSERVATION_TYPE));
            assertEquals("agent", attrs.get(AgentRunTracer.GEN_AI_OPERATION_NAME));
            assertEquals("api", attrs.get(AgentRunTracer.CLIENT_TYPE));
            assertEquals("def-1", attrs.get(AgentRunTracer.GEN_AI_AGENT_ID));
            assertEquals("campaign-message-validation-agent", attrs.get(AgentRunTracer.GEN_AI_AGENT_NAME));
            assertEquals("fbradmin@chancetop.com", attrs.get(AgentRunTracer.USER_ID));

            var generation = recorder.spans.stream().filter(span -> !SPAN_NAME.equals(span.getName())).findFirst().orElseThrow();
            assertEquals(root.getSpanId(), generation.getParentSpanId());
            assertEquals(root.getTraceId(), generation.getTraceId());
            for (var span : recorder.spans) {
                assertFalse(span.getAttributes().toString().contains(PRIVATE_MARKER));
            }
        }
    }

    @Test
    void directLlmCallFailureRecordsOnlyTheExceptionType() {
        var provider = SdkTracerProvider.builder().addSpanProcessor(recorder).build();
        try (var sdk = OpenTelemetrySdk.builder().setTracerProvider(provider).build()) {
            useOpenTelemetry(sdk);

            assertThrows(IllegalStateException.class, () -> tracer.runDirectLLMCallWithTrace("api", "caller-1", definition(), span -> {
                throw new IllegalStateException(PRIVATE_MARKER);
            }));

            assertEquals(1, recorder.spans.size());
            var failed = span(SPAN_NAME);
            assertEquals(StatusCode.ERROR, failed.getStatus().getStatusCode());
            assertEquals("IllegalStateException", failed.getStatus().getDescription());
            assertFalse(failed.getAttributes().toString().contains(PRIVATE_MARKER));
        }
    }

    private void useOpenTelemetry(OpenTelemetrySdk sdk) {
        tracer.telemetryConfig = mock(TelemetryConfig.class);
        when(tracer.telemetryConfig.getOpenTelemetry()).thenReturn(sdk);
    }

    private AgentDefinition definition() {
        var definition = new AgentDefinition();
        definition.id = "def-1";
        definition.name = "campaign-message-validation-agent";
        return definition;
    }

    private SpanData span(String name) {
        return recorder.spans.stream().filter(span -> name.equals(span.getName())).findFirst().orElseThrow();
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
