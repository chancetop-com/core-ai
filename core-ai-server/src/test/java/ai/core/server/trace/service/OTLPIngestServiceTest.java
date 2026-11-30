package ai.core.server.trace.service;

import ai.core.server.domain.GatewayModelConfig;
import ai.core.server.gateway.GatewayModelStore;
import ai.core.server.run.AgentRunStore;
import ai.core.server.session.ChatSessionStore;
import ai.core.server.trace.SpanStore;
import ai.core.server.trace.TraceIdentityField;
import ai.core.server.trace.TraceStore;
import ai.core.server.trace.TraceUpdate;
import ai.core.server.trace.domain.Span;
import ai.core.server.trace.domain.SpanType;
import ai.core.server.trace.domain.Trace;
import ai.core.server.trace.domain.TraceStatus;
import com.google.protobuf.ByteString;
import io.opentelemetry.proto.collector.trace.v1.ExportTraceServiceRequest;
import io.opentelemetry.proto.common.v1.AnyValue;
import io.opentelemetry.proto.common.v1.KeyValue;
import io.opentelemetry.proto.trace.v1.ResourceSpans;
import io.opentelemetry.proto.trace.v1.ScopeSpans;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class OTLPIngestServiceTest {
    private GatewayModelStore gatewayModelStore;
    private TraceStore traceStore;
    private SpanStore spanStore;

    @Test
    void calculatesGpt6LunaCatalogCostAndRollsUpTraceCost() {
        var service = service();
        when(gatewayModelStore.listByModelId(anyString())).thenReturn(List.of());
        when(traceStore.findByTraceId(anyString())).thenReturn(new Trace());

        service.ingest(request(span("chat",
            attr("gen_ai.request.model", "gpt-6-luna"),
            attr("gen_ai.usage.input_tokens", "1000"),
            attr("gen_ai.usage.cached_tokens", "400"),
            attr("gen_ai.usage.output_tokens", "200"))));

        var inserted = ArgumentCaptor.forClass(Span.class);
        verify(spanStore).insertIfAbsent(inserted.capture());
        assertEquals(0.000164, inserted.getValue().costUsd, 1e-12);
        assertEquals("model_catalog", inserted.getValue().costSource);
        assertEquals("gpt-6-luna", inserted.getValue().pricingModelId);

        var updates = ArgumentCaptor.forClass(TraceUpdate.class);
        verify(traceStore, atLeastOnce()).update(updates.capture());
        var costUpdate = updates.getAllValues().stream()
            .filter(update -> update.costUsdDelta != null)
            .findFirst().orElseThrow();
        assertEquals(0.000164, costUpdate.costUsdDelta, 1e-12);
    }

    @Test
    void calculatesCostFromGatewayModelPrice() {
        var service = service();
        var model = new GatewayModelConfig();
        model.modelId = "gpt-5.6-terra";
        model.inputPricePer1MTokens = 2D;
        model.outputPricePer1MTokens = 8D;
        when(gatewayModelStore.listByModelId("gpt-5.6-terra")).thenReturn(List.of(model));
        when(traceStore.findByTraceId(anyString())).thenReturn(new Trace());

        service.ingest(request(span("chat",
            attr("gen_ai.request.model", "gpt-5.6-terra"),
            attr("gen_ai.usage.input_tokens", "1000000"),
            attr("gen_ai.usage.output_tokens", "500000"))));

        var inserted = ArgumentCaptor.forClass(Span.class);
        verify(spanStore).insertIfAbsent(inserted.capture());
        assertEquals(6D, inserted.getValue().costUsd);
        assertEquals("gateway_model", inserted.getValue().costSource);
        assertEquals("gpt-5.6-terra", inserted.getValue().pricingModelId);
    }

    @Test
    void recordsTheModelThatServedAfterGatewayFailover() {
        var service = service();
        when(gatewayModelStore.listByModelId(anyString())).thenReturn(List.of());
        when(traceStore.findByTraceId(anyString())).thenReturn(new Trace());

        service.ingest(request(span("chat",
            attr("gen_ai.request.model", "deepseek-flash"),
            attr("gen_ai.resolved_model", "gpt-6-luna"),
            attr("gen_ai.usage.input_tokens", "1000"),
            attr("gen_ai.usage.output_tokens", "100"))));

        var inserted = ArgumentCaptor.forClass(Span.class);
        verify(spanStore).insertIfAbsent(inserted.capture());
        assertEquals("deepseek-flash", inserted.getValue().model);
        assertEquals("gpt-6-luna", inserted.getValue().resolvedModel);
    }

    @Test
    void gatewayModelPriceSplitsCachedInputAndAppliesPeakMultiplier() {
        var service = service();
        var model = new GatewayModelConfig();
        model.modelId = "deepseek-v4-pro";
        model.inputPricePer1MTokens = 6.521739e-01D;
        model.outputPricePer1MTokens = 1.956522D;
        model.cacheReadInputPricePer1MTokens = 2.173913e-02D;
        model.peakPriceMultiplier = 2D;
        when(gatewayModelStore.listByModelId("deepseek-v4-pro")).thenReturn(List.of(model));
        when(traceStore.findByTraceId(anyString())).thenReturn(new Trace());

        long startNanos = Instant.parse("2026-08-18T02:00:00Z").toEpochMilli() * 1_000_000L;
        service.ingest(request(span(startNanos, "chat",
            attr("gen_ai.request.model", "deepseek-v4-pro"),
            attr("gen_ai.usage.input_tokens", "1000000"),
            attr("gen_ai.usage.cached_tokens", "900000"),
            attr("gen_ai.usage.output_tokens", "100000"))));

        var inserted = ArgumentCaptor.forClass(Span.class);
        verify(spanStore).insertIfAbsent(inserted.capture());
        assertEquals((0.06521739 + 0.019565217 + 0.1956522) * 2, inserted.getValue().costUsd, 1e-9);
        assertEquals("gateway_model", inserted.getValue().costSource);
    }

    @Test
    void gatewayModelPriceOverridesUpstreamCostAttribute() {
        var service = service();
        var model = new GatewayModelConfig();
        model.modelId = "deepseek-v4-pro";
        model.inputPricePer1MTokens = 1D;
        model.outputPricePer1MTokens = 2D;
        when(gatewayModelStore.listByModelId("deepseek-v4-pro")).thenReturn(List.of(model));
        when(traceStore.findByTraceId(anyString())).thenReturn(new Trace());

        service.ingest(request(span("chat",
            attr("gen_ai.request.model", "deepseek-v4-pro"),
            attr("gen_ai.usage.input_tokens", "1000000"),
            attr("gen_ai.usage.output_tokens", "500000"),
            attr("gen_ai.usage.cost_usd", "0.001"))));

        var inserted = ArgumentCaptor.forClass(Span.class);
        verify(spanStore).insertIfAbsent(inserted.capture());
        assertEquals(2D, inserted.getValue().costUsd);
        assertEquals("gateway_model", inserted.getValue().costSource);
    }

    @Test
    void rootOperationSpanUsesAgentNameForTraceTitle() {
        var service = service();
        when(traceStore.findByTraceId(anyString())).thenReturn(new Trace());

        service.ingest(request(span("agent.run",
            attr("langfuse.observation.type", "agent"),
            attr("gen_ai.agent.name", "Xander-test (1)"),
            attr("gen_ai.agent.id", "agent-123"))));

        var inserted = ArgumentCaptor.forClass(Trace.class);
        verify(traceStore).insertIfAbsent(inserted.capture());
        assertEquals("Xander-test (1)", inserted.getValue().name);
        assertEquals("Xander-test (1)", inserted.getValue().agentName);
    }

    @Test
    void stripsDuplicatedPayloadAttributesFromStoredSpan() {
        var service = service();
        when(traceStore.findByTraceId(anyString())).thenReturn(new Trace());

        var input = "{\"messages\":[{\"role\":\"user\",\"content\":\"hello\"}]}";
        var output = "{\"role\":\"assistant\",\"content\":\"hi\"}";
        service.ingest(request(span("agent.run",
            attr("langfuse.observation.type", "agent"),
            attr("langfuse.observation.input", input),
            attr("langfuse.observation.output", output),
            attr("gen_ai.prompt", input),
            attr("gen_ai.completion", output),
            attr("gen_ai.usage.input_tokens", "10"),
            attr("gen_ai.usage.output_tokens", "5"))));

        var inserted = ArgumentCaptor.forClass(Span.class);
        verify(spanStore).insertIfAbsent(inserted.capture());
        var span = inserted.getValue();
        assertEquals(input, span.input);
        assertEquals(output, span.output);
        assertNull(span.attributes.get("langfuse.observation.input"));
        assertNull(span.attributes.get("langfuse.observation.output"));
        assertNull(span.attributes.get("gen_ai.prompt"));
        assertNull(span.attributes.get("gen_ai.completion"));
        assertEquals("agent", span.attributes.get("langfuse.observation.type"));
    }

    @Test
    void keepsLangfuseAttributeWhenItDiffersFromSpanPayload() {
        var service = service();
        when(traceStore.findByTraceId(anyString())).thenReturn(new Trace());

        var attributeInput = "{\"messages\":[{\"role\":\"user\",\"content\":\"from attribute\"}]}";
        var spanInput = "{\"messages\":[{\"role\":\"user\",\"content\":\"from prompt\"}]}";
        service.ingest(request(span("chat",
            attr("gen_ai.prompt", spanInput),
            attr("langfuse.observation.input", attributeInput))));

        var inserted = ArgumentCaptor.forClass(Span.class);
        verify(spanStore).insertIfAbsent(inserted.capture());
        assertEquals(spanInput, inserted.getValue().input);
        assertEquals(attributeInput, inserted.getValue().attributes.get("langfuse.observation.input"));
    }

    @Test
    void gatewaySpansWithSameSessionIdMergeIntoSameTrace() {
        var service = service();
        when(traceStore.existsByTraceId(anyString())).thenReturn(Boolean.FALSE).thenReturn(Boolean.TRUE);
        when(traceStore.findByTraceId(anyString())).thenReturn(new Trace());

        service.ingest(request(span("gateway.chat.completions",
            attr("client.type", "gateway"),
            attr("session.id", "session-1"),
            attr("user.id", "user-1"))));
        service.ingest(request(span("gateway.chat.completions",
            attr("client.type", "gateway"),
            attr("session.id", "session-1"),
            attr("user.id", "user-1"))));

        var inserted = ArgumentCaptor.forClass(Span.class);
        verify(spanStore, times(2)).insertIfAbsent(inserted.capture());
        var spans = inserted.getAllValues();
        assertEquals(spans.get(0).traceId, spans.get(1).traceId);
        assertNotEquals("0".repeat(32), spans.get(0).traceId);
        verify(traceStore).insertIfAbsent(any(Trace.class));
        verify(traceStore, never()).insert(any(Trace.class));
    }

    @Test
    void gatewaySpansWithDifferentSessionIdsKeepSeparateTraces() {
        var service = service();
        when(traceStore.findByTraceId(anyString())).thenReturn(new Trace());

        service.ingest(request(span("gateway.chat.completions",
            attr("client.type", "gateway"),
            attr("session.id", "session-1"),
            attr("user.id", "user-1"))));
        service.ingest(request(span("gateway.chat.completions",
            attr("client.type", "gateway"),
            attr("session.id", "session-2"),
            attr("user.id", "user-1"))));

        var inserted = ArgumentCaptor.forClass(Span.class);
        verify(spanStore, times(2)).insertIfAbsent(inserted.capture());
        var spans = inserted.getAllValues();
        assertNotEquals(spans.get(0).traceId, spans.get(1).traceId);
    }

    @Test
    void nonGatewaySpansKeepProtoTraceId() {
        var service = service();
        when(traceStore.findByTraceId(anyString())).thenReturn(new Trace());

        service.ingest(request(span("agent.run",
            attr("session.id", "chat-session-1"),
            attr("user.id", "user-1"))));

        var inserted = ArgumentCaptor.forClass(Span.class);
        verify(spanStore).insertIfAbsent(inserted.capture());
        assertEquals("0".repeat(32), inserted.getValue().traceId);
    }

    @Test
    void mediaSpanKeepsSettledPriceAndBecomesMediaTrace() {
        var service = service();
        var model = new GatewayModelConfig();
        model.modelId = "seedance-2";
        model.inputPricePer1MTokens = 1D;
        model.outputPricePer1MTokens = 2D;
        when(gatewayModelStore.listByModelId("seedance-2")).thenReturn(List.of(model));
        when(traceStore.findByTraceId(anyString())).thenReturn(new Trace());

        service.ingest(request(span("flash_to_video",
            attr("media.type", "video"),
            attr("media.units", "5.0"),
            attr("gen_ai.operation.name", "video_generation"),
            attr("gen_ai.request.model", "seedance-2"),
            attr("gen_ai.usage.cost_usd", "0.42"),
            attr("gen_ai.usage.cost_source", "upstream"),
            attr("gen_ai.usage.pricing_model_id", "seedance-2"))));

        var insertedSpan = ArgumentCaptor.forClass(Span.class);
        verify(spanStore).insertIfAbsent(insertedSpan.capture());
        assertEquals(SpanType.MEDIA, insertedSpan.getValue().type);
        assertEquals(0.42D, insertedSpan.getValue().costUsd, 1e-9);
        assertEquals("upstream", insertedSpan.getValue().costSource);
        assertEquals("seedance-2", insertedSpan.getValue().pricingModelId);

        var insertedTrace = ArgumentCaptor.forClass(Trace.class);
        verify(traceStore).insertIfAbsent(insertedTrace.capture());
        assertEquals("media", insertedTrace.getValue().type);
        assertEquals("seedance-2", insertedTrace.getValue().model);
    }

    @Test
    void mediaSpanPayloadBecomesSpanAndTraceInputOutput() {
        var service = service();
        when(traceStore.findByTraceId(anyString())).thenReturn(new Trace());

        service.ingest(request(span("Video generation",
            attr("media.type", "video"),
            attr("gen_ai.operation.name", "video_generation"),
            attr("gen_ai.request.model", "gemini-omni-1.1-flash"),
            attr("langfuse.observation.input", "a cat surfing"),
            attr("langfuse.observation.output", "/api/media-jobs/job-1/content"))));

        var insertedSpan = ArgumentCaptor.forClass(Span.class);
        verify(spanStore).insertIfAbsent(insertedSpan.capture());
        assertEquals("a cat surfing", insertedSpan.getValue().input);
        assertEquals("/api/media-jobs/job-1/content", insertedSpan.getValue().output);

        var insertedTrace = ArgumentCaptor.forClass(Trace.class);
        verify(traceStore).insertIfAbsent(insertedTrace.capture());
        assertEquals("a cat surfing", insertedTrace.getValue().input);

        var traceUpdates = ArgumentCaptor.forClass(TraceUpdate.class);
        verify(traceStore, atLeastOnce()).update(traceUpdates.capture());
        assertTrue(traceUpdates.getAllValues().stream()
            .anyMatch(update -> "/api/media-jobs/job-1/content".equals(update.output)));
    }

    @Test
    void agentRootSpanReplacesProvisionalTraceInput() {
        var service = service();
        var provisional = new Trace();
        provisional.traceId = "0".repeat(32);
        provisional.input = "{\"messages\":[{\"role\":\"user\",\"content\":\"full request payload\"}]}";
        when(traceStore.existsByTraceId(anyString())).thenReturn(Boolean.TRUE);
        when(traceStore.findByTraceId(anyString())).thenReturn(provisional);

        service.ingest(request(span("agent.turn",
            attr("langfuse.observation.type", "agent"),
            attr("gen_ai.agent.name", "Melody's-Assistant"),
            attr("gen_ai.prompt", "remove the black frame from image 1"),
            attr("session.id", "session-1"))));

        var updates = ArgumentCaptor.forClass(TraceUpdate.class);
        verify(traceStore, atLeastOnce()).update(updates.capture());
        assertTrue(updates.getAllValues().stream()
            .anyMatch(update -> "remove the black frame from image 1".equals(update.input)));
    }

    @Test
    void gatewayRootSpanDoesNotReplaceExistingTraceInput() {
        var service = service();
        var trace = new Trace();
        trace.traceId = "0".repeat(32);
        trace.input = "first request body";
        when(traceStore.existsByTraceId(anyString())).thenReturn(Boolean.TRUE);
        when(traceStore.findByTraceId(anyString())).thenReturn(trace);

        service.ingest(request(span("gateway.chat.completions",
            attr("client.type", "gateway"),
            attr("session.id", "session-1"),
            attr("user.id", "user-1"),
            attr("langfuse.observation.input", "second request body"))));

        var updates = ArgumentCaptor.forClass(TraceUpdate.class);
        verify(traceStore, atLeastOnce()).update(updates.capture());
        assertTrue(updates.getAllValues().stream()
            .noneMatch(update -> "second request body".equals(update.input)));
    }

    @Test
    void rootSpanWithoutAgentContextStillFillsEmptyTraceInput() {
        var service = service();
        var trace = new Trace();
        trace.traceId = "0".repeat(32);
        when(traceStore.existsByTraceId(anyString())).thenReturn(Boolean.TRUE);
        when(traceStore.findByTraceId(anyString())).thenReturn(trace);

        service.ingest(request(span("agent.turn",
            attr("session.id", "session-1"),
            attr("langfuse.observation.input", "{\"messages\":[{\"role\":\"user\",\"content\":\"hello\"}]}"))));

        var updates = ArgumentCaptor.forClass(TraceUpdate.class);
        verify(traceStore, atLeastOnce()).update(updates.capture());
        assertTrue(updates.getAllValues().stream()
            .anyMatch(update -> update.input != null && update.input.contains("hello")));
    }

    @Test
    void recordsTtftFromGenAiAttributeOnTheSpan() {
        var service = service();
        when(traceStore.findByTraceId(anyString())).thenReturn(new Trace());

        service.ingest(request(span("chat",
            attr("gen_ai.request.model", "gpt-5.6-terra"),
            attr("gen_ai.response.time_to_first_token_ms", "1840"),
            attr("gen_ai.usage.input_tokens", "10"),
            attr("gen_ai.usage.output_tokens", "20"))));

        var inserted = ArgumentCaptor.forClass(Span.class);
        verify(spanStore).insertIfAbsent(inserted.capture());
        assertEquals(1840L, inserted.getValue().ttftMs);
    }

    @Test
    void recordsFirstContentAndReasoningTokensFromGenAiAttributes() {
        var service = service();
        when(traceStore.findByTraceId(anyString())).thenReturn(new Trace());

        service.ingest(request(span("chat",
            attr("gen_ai.request.model", "gpt-6-luna"),
            attr("gen_ai.response.time_to_first_token_ms", "1200"),
            attr("gen_ai.response.first_content_ms", "240000"),
            attr("gen_ai.usage.output_tokens", "14893"),
            attr("gen_ai.usage.reasoning_tokens", "14500"))));

        var inserted = ArgumentCaptor.forClass(Span.class);
        verify(spanStore).insertIfAbsent(inserted.capture());
        assertEquals(1200L, inserted.getValue().ttftMs);
        assertEquals(240000L, inserted.getValue().firstContentMs);
        assertEquals(14500L, inserted.getValue().reasoningTokens);
    }

    @Test
    void recordsServingProviderOnSpanAndTrace() {
        var service = service();
        when(gatewayModelStore.listByModelId(anyString())).thenReturn(List.of());
        when(traceStore.findByTraceId(anyString())).thenReturn(new Trace());

        service.ingest(request(span("chat",
            attr("gen_ai.request.model", "deepseek-flash"),
            attr("gateway.provider.id", "provider-1"))));

        var inserted = ArgumentCaptor.forClass(Span.class);
        verify(spanStore).insertIfAbsent(inserted.capture());
        assertEquals("provider-1", inserted.getValue().providerId);

        var updates = ArgumentCaptor.forClass(TraceUpdate.class);
        verify(traceStore, atLeastOnce()).update(updates.capture());
        assertTrue(updates.getAllValues().stream()
            .anyMatch(update -> "provider-1".equals(update.providerId)));
    }

    @Test
    void leavesTtftNullWhenTheCallDidNotReportIt() {
        var service = service();
        when(traceStore.findByTraceId(anyString())).thenReturn(new Trace());

        service.ingest(request(span("chat", attr("gen_ai.request.model", "gpt-5.6-terra"))));

        var inserted = ArgumentCaptor.forClass(Span.class);
        verify(spanStore).insertIfAbsent(inserted.capture());
        assertNull(inserted.getValue().ttftMs);
    }

    @Test
    void startedRootSpanCreatesAttributedTrace() {
        var service = service();
        when(traceStore.existsByTraceId(anyString())).thenReturn(Boolean.FALSE);

        service.traceStarted("0".repeat(32), "agent.run", 1_000L,
            Map.of("session.id", "run:2de32893", "user.id", "api:c1791592", "client.type", "api",
                "gen_ai.agent.name", "SEO - GBP Content Agent", "gen_ai.agent.id", "a-1"),
            Map.of("service.name", "core-ai-server", "deployment.environment", "uat"));

        var inserted = ArgumentCaptor.forClass(Trace.class);
        verify(traceStore).insertIfAbsent(inserted.capture());
        var trace = inserted.getValue();
        assertEquals("0".repeat(32), trace.traceId);
        assertEquals("SEO - GBP Content Agent", trace.name);
        assertEquals("SEO - GBP Content Agent", trace.agentName);
        assertEquals("a-1", trace.agentId);
        assertEquals("run:2de32893", trace.sessionId);
        assertEquals("api:c1791592", trace.userId);
        assertEquals("api", trace.source);
        assertEquals("agent", trace.type);
        assertEquals(TraceStatus.RUNNING, trace.status);
        assertEquals(0L, trace.durationMs);
        assertNull(trace.completedAt);
        assertEquals("core-ai-server", trace.metadata.get("service"));
    }

    @Test
    void startedSpanLeavesExistingTraceAlone() {
        var service = service();
        when(traceStore.existsByTraceId("0".repeat(32))).thenReturn(Boolean.TRUE);

        service.traceStarted("0".repeat(32), "agent.run", 1_000L, Map.of("user.id", "u-1"), Map.of());

        verify(traceStore, never()).insert(any(Trace.class));
        verify(traceStore, never()).insertIfAbsent(any(Trace.class));
    }

    @Test
    @SuppressWarnings("unchecked")
    void startedRootSpanBackfillsIdentityWhenAChildSpanCreatedTheTraceFirst() {
        var service = service();
        when(traceStore.existsByTraceId("0".repeat(32))).thenReturn(Boolean.TRUE);

        service.traceStarted("0".repeat(32), "agent.run", 1_000L,
            Map.of("user.id", "u-1", "session.id", "run:1", "gen_ai.agent.name", "agent-1"), Map.of());

        verify(traceStore, never()).insert(any(Trace.class));
        verify(traceStore, never()).insertIfAbsent(any(Trace.class));
        ArgumentCaptor<Map<TraceIdentityField, String>> values = ArgumentCaptor.forClass(Map.class);
        verify(traceStore).backfillIdentity(eq("0".repeat(32)), values.capture());
        assertEquals("u-1", values.getValue().get(TraceIdentityField.USER_ID));
        assertEquals("run:1", values.getValue().get(TraceIdentityField.SESSION_ID));
        assertEquals("agent-1", values.getValue().get(TraceIdentityField.AGENT_NAME));
    }

    private OTLPIngestService service() {
        var service = new OTLPIngestService();
        traceStore = mock(TraceStore.class);
        service.traceStore = traceStore;
        spanStore = mock(SpanStore.class);
        service.spanStore = spanStore;
        service.agentRunStore = mock(AgentRunStore.class);
        service.chatSessionStore = mock(ChatSessionStore.class);
        service.modelPricingService = new ModelPricingService();
        service.bodyStore = new TraceBodyStore();
        gatewayModelStore = mock(GatewayModelStore.class);
        service.modelPricingService.gatewayModelStore = gatewayModelStore;
        when(traceStore.existsByTraceId(anyString())).thenReturn(Boolean.FALSE);
        when(traceStore.insertIfAbsent(any(Trace.class))).thenReturn(Boolean.TRUE);
        when(spanStore.insertIfAbsent(any(Span.class))).thenReturn(Boolean.TRUE);
        when(spanStore.tokenTotals(any())).thenReturn(List.of());
        return service;
    }

    private ExportTraceServiceRequest request(io.opentelemetry.proto.trace.v1.Span span) {
        return ExportTraceServiceRequest.newBuilder()
            .addResourceSpans(ResourceSpans.newBuilder()
                .addScopeSpans(ScopeSpans.newBuilder().addSpans(span)))
            .build();
    }

    private io.opentelemetry.proto.trace.v1.Span span(String name, KeyValue... attrs) {
        return span(1_000_000L, name, attrs);
    }

    private io.opentelemetry.proto.trace.v1.Span span(long startNanos, String name, KeyValue... attrs) {
        var builder = io.opentelemetry.proto.trace.v1.Span.newBuilder()
            .setTraceId(ByteString.copyFrom(new byte[16]))
            .setSpanId(ByteString.copyFrom(new byte[8]))
            .setName(name)
            .setStartTimeUnixNano(startNanos)
            .setEndTimeUnixNano(startNanos + 1_000_000L);
        for (var attr : attrs) {
            builder.addAttributes(attr);
        }
        return builder.build();
    }

    private KeyValue attr(String key, String value) {
        return KeyValue.newBuilder()
            .setKey(key)
            .setValue(AnyValue.newBuilder().setStringValue(value))
            .build();
    }
}
