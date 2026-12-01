package ai.core.server.sandboxhub;

import ai.core.server.domain.HubCall;
import ai.core.server.domain.HubCallErrorSample;
import ai.core.server.hub.HubCallAuditService;
import ai.core.server.hub.HubCallListFilter;
import ai.core.server.hub.HubCallRollupDelta;
import ai.core.server.hub.HubCallStore;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.context.Context;
import io.opentelemetry.sdk.OpenTelemetrySdk;
import io.opentelemetry.sdk.trace.ReadWriteSpan;
import io.opentelemetry.sdk.trace.ReadableSpan;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.SpanProcessor;
import io.opentelemetry.sdk.trace.data.SpanData;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Verifies D3 / B-4 / C3-A: isolated Job Trace + Span Rollup (6,000 calls <= 10 spans),
 * incremental delta Upsert across simulated pod restarts (zero reset to 0),
 * success=NULL while running vs finalized on terminal, and error signature deduplication.
 *
 * @author stephen
 */
class JobTelemetryRollupTest {
    private static void injectField(Object target, String name, Object value) throws Exception {
        Field f = target.getClass().getDeclaredField(name);
        f.setAccessible(true);
        f.set(target, value);
    }

    private static void recordBatch(JobTelemetryRollup rollup, HubCallAuditService audit, int start, int end, boolean withErrors) {
        for (int i = start; i < end; i++) {
            boolean err = withErrors && (i == 4_000 || i == 4_500 || i == 5_999);
            rollup.recordCall(new JobTelemetryRollup.CallObservation(
                    "st-backfill-1", "sess-1", "user-1", "sb-1",
                    "update_dataset_record", "dataset", "ds-1", "{\"id\":" + i + "}",
                    withErrors ? 30L : 25L, 64, err, err ? "timeout updating record " + i : null, 0L, 0L, true
            ), audit);
        }
    }

    @Test
    @SuppressWarnings("try")
    void sixThousandCallsRollUpIntoAtMostTenSpansAndOneIncrementalAuditRow() throws Exception {
        var exporter = new RecordingSpans();
        var provider = SdkTracerProvider.builder().addSpanProcessor(exporter).build();
        var otel = OpenTelemetrySdk.builder().setTracerProvider(provider).build();
        var store = new IncrementalMemoryHubCallStore();
        var audit = new HubCallAuditService();
        injectField(audit, "callStore", store);

        var mainSpan = otel.getTracer("main").spanBuilder("agent.turn").startSpan();
        var mainTraceId = mainSpan.getSpanContext().getTraceId();
        try (var scope = mainSpan.makeCurrent()) {
            var rollupPod1 = new JobTelemetryRollup(otel.getTracer("job"), 3_600_000L);
            recordBatch(rollupPod1, audit, 0, 3_000, false);
            rollupPod1.flushJob("st-backfill-1", false, audit);

            var midRow = store.rows.get("rollup:st-backfill-1:update_dataset_record");
            assertNotNull(midRow);
            assertEquals(Boolean.TRUE, midRow.aggregated);
            assertEquals(3_000L, midRow.callCount);
            assertNull(midRow.success, "B-4: running aggregated row must keep success=NULL");

            var rollupPod2 = new JobTelemetryRollup(otel.getTracer("job"), 3_600_000L);
            recordBatch(rollupPod2, audit, 3_000, 6_000, true);
            rollupPod2.flushJob("st-backfill-1", true, audit);

            assertFinalRow(store, mainTraceId);
        } finally {
            mainSpan.end();
            provider.shutdown();
        }
        assertRolledUpSpans(exporter, mainTraceId);
    }

    private void assertFinalRow(IncrementalMemoryHubCallStore store, String mainTraceId) {
        assertEquals(1, store.rows.size(), "D3: 6,000 calls must aggregate into exactly 1 hub_calls row");
        var finalRow = store.rows.get("rollup:st-backfill-1:update_dataset_record");
        assertEquals(6_000L, finalRow.callCount);
        assertEquals(5_997L, finalRow.successCount);
        assertEquals(3L, finalRow.errorCount);
        assertEquals(Boolean.FALSE, finalRow.success, "finalized row with errors must have success=false");
        assertEquals(Boolean.TRUE, finalRow.isError);
        assertNotNull(finalRow.jobTraceId);
        assertNotEquals(mainTraceId, finalRow.jobTraceId, "Job Trace must be isolated from main conversation trace");
        assertNotNull(finalRow.errorSamples);
        assertEquals(1, finalRow.errorSamples.size());
        assertEquals(3L, finalRow.errorSamples.getFirst().count);
        assertEquals("timeout updating record <n>", finalRow.errorSamples.getFirst().signature);
    }

    private void assertRolledUpSpans(RecordingSpans exporter, String mainTraceId) {
        var jobSpans = exporter.getFinishedSpanItems().stream()
                .filter(s -> !s.getTraceId().equals(mainTraceId))
                .toList();
        assertTrue(jobSpans.stream().noneMatch(s -> s.getTraceId().equals(mainTraceId)));
        long rollupSpans = jobSpans.stream().filter(s -> s.getName().equals("sdk.rollup.update_dataset_record")).count();
        assertEquals(2, rollupSpans, "one rollup span per pod flush");
        long totalRolledUp = jobSpans.stream()
                .filter(s -> s.getName().equals("sdk.rollup.update_dataset_record"))
                .mapToLong(s -> {
                    var v = s.getAttributes().get(AttributeKey.longKey("calls_total"));
                    return v != null ? v : 0L;
                }).sum();
        assertEquals(5_987L, totalRolledUp);
    }

    @Test
    void singlePodSixThousandNormalCallsEmitAtMostTenSpansTotal() {
        var exporter = new RecordingSpans();
        var provider = SdkTracerProvider.builder()
                .addSpanProcessor(exporter)
                .build();
        var otel = OpenTelemetrySdk.builder().setTracerProvider(provider).build();
        try {
            var rollup = new JobTelemetryRollup(otel.getTracer("job"), 3_600_000L);
            for (int i = 0; i < 6_000; i++) {
                rollup.recordCall(new JobTelemetryRollup.CallObservation(
                        "st-6k", "sess-6k", "user-1", "sb-1",
                        "update_dataset_record", "dataset", "ds-1", "{}",
                        10L, 32, false, null, 0L, 0L, true
                ), null);
            }
            rollup.flushJob("st-6k", true, null);
            // 1 job root + 5 sample spans + 1 rollup span = 7 spans (<= 10 target!)
            int totalSpans = exporter.getFinishedSpanItems().size();
            assertTrue(totalSpans <= 10, "expected <= 10 spans for 6,000 calls, got " + totalSpans);
            assertEquals(7, totalSpans);
        } finally {
            provider.shutdown();
        }
    }

    private static final class RecordingSpans implements SpanProcessor {
        private final List<SpanData> spans = new CopyOnWriteArrayList<>();

        @Override
        public void onStart(Context parentContext, ReadWriteSpan span) {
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

        List<SpanData> getFinishedSpanItems() {
            return spans;
        }
    }

    private static final class IncrementalMemoryHubCallStore implements HubCallStore {
        final Map<String, HubCall> rows = new ConcurrentHashMap<>();

        @Override
        public void insert(HubCall call) {
            rows.put(call.id, call);
        }

        @Override
        public void finish(String callId, long durationMs, Integer outputBytes, boolean success, Integer statusCode, String errorMessage) {
        }

        @Override
        public void attachRun(String callId, String taskId, String contextId, Long inputTokens, Long outputTokens) {
        }

        @Override
        public void attachResult(String callId, String refId, Long inputTokens, Long outputTokens) {
        }

        @Override
        public void upsertRollupDelta(HubCallRollupDelta delta) {
            rows.compute(delta.id(), (k, existing) -> merge(existing, delta));
        }

        private HubCall merge(HubCall existing, HubCallRollupDelta delta) {
            var row = existing != null ? existing : new HubCall();
            if (existing == null) {
                row.id = delta.id();
                row.kind = HubCallAuditService.KIND_SANDBOX_TOOL;
                row.userId = delta.userId();
                row.name = delta.toolName();
                row.aggregated = Boolean.TRUE;
                row.jobId = delta.jobId();
                row.callCount = 0L;
                row.successCount = 0L;
                row.errorCount = 0L;
                row.durationMs = 0L;
                row.createdAt = ZonedDateTime.now();
            }
            row.jobTraceId = delta.jobTraceId();
            row.callCount += delta.callCountDelta();
            row.successCount += delta.successCountDelta();
            row.errorCount += delta.errorCountDelta();
            row.durationMs += delta.totalDurationMsDelta();
            if (delta.errorSamples() != null && !delta.errorSamples().isEmpty()) {
                row.errorSamples = delta.errorSamples().stream().map(s -> {
                    var c = new HubCallErrorSample();
                    c.signature = s.signature;
                    c.argsHash = s.argsHash;
                    c.argsPreview = s.argsPreview;
                    c.errorMessage = s.errorMessage;
                    c.firstOccurredAt = s.firstOccurredAt;
                    c.lastOccurredAt = s.lastOccurredAt;
                    c.count = s.count;
                    return c;
                }).toList();
            }
            if (delta.terminal()) {
                row.success = row.errorCount == 0L;
                row.isError = row.errorCount > 0L;
            } else {
                row.success = null;
            }
            return row;
        }

        @Override
        public HubCallPage list(HubCallListFilter filter) {
            return new HubCallPage(rows.size(), List.copyOf(rows.values()));
        }

        @Override
        public int deleteOlderThan(ZonedDateTime cutoff) {
            return 0;
        }
    }
}
