package ai.core.server.sandboxhub;

import ai.core.server.domain.HubCallErrorSample;
import ai.core.server.hub.HubCallAuditService;
import ai.core.server.hub.HubCallRollupDelta;
import io.opentelemetry.api.GlobalOpenTelemetry;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanContext;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.api.trace.Tracer;
import io.opentelemetry.context.Context;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/**
 * Isolates background sandbox job Hub SDK calls from the main conversation trace and rolls up
 * high-frequency calls into bounded OTel summary spans plus incremental {@code hub_calls} deltas (D3 / B-4).
 * <p>
 * Failure-isolated by design: any telemetry or audit failure is caught and logged, never disrupting execution.
 *
 * @author stephen
 */
public class JobTelemetryRollup {
    static final int DEFAULT_SAMPLE_LIMIT = 5;
    static final int DEFAULT_ERROR_SLOW_SPAN_LIMIT = 50;
    static final long DEFAULT_SLOW_THRESHOLD_MS = 5_000L;
    static final long DEFAULT_FLUSH_INTERVAL_MS = 60_000L;
    static final int MAX_ERROR_SIGNATURES = 10;

    private static final Logger LOGGER = LoggerFactory.getLogger(JobTelemetryRollup.class);
    private static final Pattern UUID_PATTERN = Pattern.compile("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");
    private static final Pattern LONG_HEX_PATTERN = Pattern.compile("\\b[0-9a-fA-F]{12,}\\b");
    private static final Pattern NUMBER_PATTERN = Pattern.compile("\\b\\d+\\b");
    private static final int PREVIEW_MAX_CHARS = 512;

    private static final AttributeKey<String> ATTR_JOB_ID = AttributeKey.stringKey("sandbox.job.id");
    private static final AttributeKey<String> ATTR_SESSION_ID = AttributeKey.stringKey("session.id");
    private static final AttributeKey<String> ATTR_TOOL_NAME = AttributeKey.stringKey("tool.name");
    private static final AttributeKey<Long> ATTR_CALLS_TOTAL = AttributeKey.longKey("calls_total");
    private static final AttributeKey<Long> ATTR_CALLS_FAILED = AttributeKey.longKey("calls_failed");
    private static final AttributeKey<Long> ATTR_AVG_MS = AttributeKey.longKey("avg_ms");
    private static final AttributeKey<Long> ATTR_MIN_MS = AttributeKey.longKey("min_ms");
    private static final AttributeKey<Long> ATTR_MAX_MS = AttributeKey.longKey("max_ms");

    static String normalizeErrorSignature(String errorMessage) {
        if (errorMessage == null || errorMessage.isBlank()) return "unknown_error";
        var s = UUID_PATTERN.matcher(errorMessage).replaceAll("<uuid>");
        s = LONG_HEX_PATTERN.matcher(s).replaceAll("<hex>");
        s = NUMBER_PATTERN.matcher(s).replaceAll("<n>");
        s = s.trim().replaceAll("\\s+", " ");
        return s.length() <= 160 ? s : s.substring(0, 160);
    }

    private static String sha256(String value) {
        if (value == null) return null;
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            return null;
        }
    }

    private static String truncate(String value) {
        if (value == null) return null;
        return value.length() <= PREVIEW_MAX_CHARS ? value : value.substring(0, PREVIEW_MAX_CHARS);
    }

    private final Tracer tracer;
    private final long flushIntervalMs;
    private final Map<String, JobState> jobs = new ConcurrentHashMap<>();

    public JobTelemetryRollup() {
        this(GlobalOpenTelemetry.getTracer("ai.core.sandbox.job"), DEFAULT_FLUSH_INTERVAL_MS);
    }

    public JobTelemetryRollup(Tracer tracer, long flushIntervalMs) {
        this.tracer = tracer;
        this.flushIntervalMs = flushIntervalMs;
    }

    public void recordCall(CallObservation obs, HubCallAuditService auditService) {
        try {
            var jobState = jobs.computeIfAbsent(obs.jobId(), id -> createJobState(id, obs.sessionId()));
            var bucket = jobState.buckets.computeIfAbsent(obs.toolName(), name -> new ToolBucket(obs, jobState.traceId));

            boolean emitSampleSpan;
            boolean emitErrorOrSlowSpan;
            HubCallRollupDelta flushDelta = null;
            SpanRollupSummary spanSummary = null;

            synchronized (bucket) {
                bucket.totalSeen++;
                emitSampleSpan = bucket.totalSeen <= DEFAULT_SAMPLE_LIMIT;
                boolean slowOrError = obs.isError() || obs.durationMs() >= DEFAULT_SLOW_THRESHOLD_MS;
                emitErrorOrSlowSpan = !emitSampleSpan && slowOrError && bucket.errorSlowSpansEmitted < DEFAULT_ERROR_SLOW_SPAN_LIMIT;
                if (emitErrorOrSlowSpan) {
                    bucket.errorSlowSpansEmitted++;
                }

                if (obs.aggregateAudit()) {
                    bucket.recordDelta(obs);
                }
                if (!emitSampleSpan && !emitErrorOrSlowSpan) {
                    bucket.recordSpanDelta(obs.durationMs(), obs.isError());
                }

                long now = System.currentTimeMillis();
                if (now - bucket.lastFlushMs >= flushIntervalMs) {
                    bucket.lastFlushMs = now;
                    spanSummary = bucket.drainSpanSummary();
                    if (obs.aggregateAudit()) {
                        flushDelta = bucket.drainAuditDelta(false);
                    }
                }
            }

            if (emitSampleSpan || emitErrorOrSlowSpan) {
                emitIndividualSpan(jobState.rootContext, obs);
            }
            if (spanSummary != null && spanSummary.count > 0) {
                emitRollupSpan(jobState.rootContext, obs.jobId(), obs.toolName(), spanSummary);
            }
            if (flushDelta != null && auditService != null) {
                auditService.recordRollupDelta(flushDelta);
            }
        } catch (RuntimeException e) {
            LOGGER.warn("job telemetry rollup record failed, jobId={}, tool={}", obs.jobId(), obs.toolName(), e);
        }
    }

    /** Flushes all periodic/final spans and incremental {@code hub_calls} deltas for {@code jobId}. */
    public void flushJob(String jobId, boolean terminal, HubCallAuditService auditService) {
        if (jobId == null || jobId.isBlank()) return;
        try {
            var jobState = terminal ? jobs.remove(jobId) : jobs.get(jobId);
            if (jobState == null) return;
            for (var entry : jobState.buckets.entrySet()) {
                var bucket = entry.getValue();
                SpanRollupSummary spanSummary;
                HubCallRollupDelta auditDelta;
                synchronized (bucket) {
                    bucket.lastFlushMs = System.currentTimeMillis();
                    spanSummary = bucket.drainSpanSummary();
                    auditDelta = bucket.aggregateAudit ? bucket.drainAuditDelta(terminal) : null;
                }
                if (spanSummary != null && spanSummary.count > 0) {
                    emitRollupSpan(jobState.rootContext, jobId, entry.getKey(), spanSummary);
                }
                if (auditDelta != null && auditService != null) {
                    auditService.recordRollupDelta(auditDelta);
                }
            }
            if (terminal && jobState.rootSpan != null) {
                jobState.rootSpan.end();
            }
        } catch (RuntimeException e) {
            LOGGER.warn("job telemetry rollup flush failed, jobId={}", jobId, e);
        }
    }

    public String jobTraceId(String jobId) {
        var state = jobs.get(jobId);
        return state != null ? state.traceId : null;
    }

    private JobState createJobState(String jobId, String sessionId) {
        // Explicit setNoParent() creates a fresh independent Job Trace completely detached from lastLLMSpanContext.
        var spanBuilder = tracer.spanBuilder("sandbox.job")
                .setNoParent()
                .setSpanKind(SpanKind.INTERNAL)
                .setAttribute(ATTR_JOB_ID, jobId);
        if (sessionId != null) {
            spanBuilder.setAttribute(ATTR_SESSION_ID, sessionId);
        }
        var rootSpan = spanBuilder.startSpan();
        var rootCtx = rootSpan.getSpanContext();
        return new JobState(rootSpan, rootCtx, rootCtx.isValid() ? rootCtx.getTraceId() : null);
    }

    private void emitIndividualSpan(SpanContext jobRootContext, CallObservation obs) {
        var builder = tracer.spanBuilder("sdk.call." + obs.toolName())
                .setSpanKind(SpanKind.INTERNAL)
                .setAttribute(ATTR_JOB_ID, obs.jobId())
                .setAttribute(ATTR_TOOL_NAME, obs.toolName());
        if (jobRootContext != null && jobRootContext.isValid()) {
            builder.setParent(Context.root().with(Span.wrap(jobRootContext)));
        } else {
            builder.setNoParent();
        }
        var span = builder.startSpan();
        try {
            if (obs.isError()) {
                span.setStatus(StatusCode.ERROR, obs.errorMessage() != null ? obs.errorMessage() : "error");
            }
        } finally {
            span.end();
        }
    }

    private void emitRollupSpan(SpanContext jobRootContext, String jobId, String toolName, SpanRollupSummary summary) {
        var builder = tracer.spanBuilder("sdk.rollup." + toolName)
                .setSpanKind(SpanKind.INTERNAL)
                .setAttribute(ATTR_JOB_ID, jobId)
                .setAttribute(ATTR_TOOL_NAME, toolName)
                .setAttribute(ATTR_CALLS_TOTAL, summary.count)
                .setAttribute(ATTR_CALLS_FAILED, summary.errorCount)
                .setAttribute(ATTR_AVG_MS, summary.count > 0 ? summary.totalMs / summary.count : 0L)
                .setAttribute(ATTR_MIN_MS, summary.minMs)
                .setAttribute(ATTR_MAX_MS, summary.maxMs);
        if (jobRootContext != null && jobRootContext.isValid()) {
            builder.setParent(Context.root().with(Span.wrap(jobRootContext)));
        } else {
            builder.setNoParent();
        }
        var span = builder.startSpan();
        if (summary.errorCount > 0) {
            span.setStatus(StatusCode.ERROR, summary.errorCount + " failed calls in rollup");
        }
        span.end();
    }

    public record CallObservation(
            String jobId,
            String sessionId,
            String userId,
            String sandboxId,
            String toolName,
            String toolKind,
            String refId,
            String argumentsJson,
            long durationMs,
            int outputBytes,
            boolean isError,
            String errorMessage,
            long inputTokens,
            long outputTokens,
            boolean aggregateAudit
    ) {
    }

    private static final class JobState {
        final Span rootSpan;
        final SpanContext rootContext;
        final String traceId;
        final Map<String, ToolBucket> buckets = new ConcurrentHashMap<>();

        JobState(Span rootSpan, SpanContext rootContext, String traceId) {
            this.rootSpan = rootSpan;
            this.rootContext = rootContext;
            this.traceId = traceId;
        }
    }

    private record SpanRollupSummary(long count, long errorCount, long totalMs, long minMs, long maxMs) {
    }

    private static final class ToolBucket {
        final String rowId;
        final String jobId;
        final String userId;
        final String sessionId;
        final String sandboxId;
        final String toolName;
        final String toolKind;
        final String refId;
        final String jobTraceId;
        final boolean aggregateAudit;

        long totalSeen;
        int errorSlowSpansEmitted;
        long lastFlushMs = System.currentTimeMillis();

        // Span rollup window
        long spanCount;
        long spanErrors;
        long spanTotalMs;
        long spanMinMs = Long.MAX_VALUE;
        long spanMaxMs;

        // Audit delta window (drained atomically on each flush)
        long callCountDelta;
        long successCountDelta;
        long errorCountDelta;
        long totalDurationMsDelta;
        Long minDurationMs;
        Long maxDurationMs;
        long outputBytesDelta;
        long inputTokensDelta;
        long outputTokensDelta;
        ZonedDateTime firstCallAt;
        ZonedDateTime lastCallAt;
        String lastErrorMessage;
        final Map<String, HubCallErrorSample> errorSamples = new LinkedHashMap<>();

        ToolBucket(CallObservation first, String jobTraceId) {
            this.rowId = "rollup:" + first.jobId() + ":" + first.toolName();
            this.jobId = first.jobId();
            this.userId = first.userId();
            this.sessionId = first.sessionId();
            this.sandboxId = first.sandboxId();
            this.toolName = first.toolName();
            this.toolKind = first.toolKind();
            this.refId = first.refId();
            this.jobTraceId = jobTraceId;
            this.aggregateAudit = first.aggregateAudit();
        }

        void recordSpanDelta(long durationMs, boolean isError) {
            spanCount++;
            if (isError) spanErrors++;
            spanTotalMs += durationMs;
            if (durationMs < spanMinMs) spanMinMs = durationMs;
            if (durationMs > spanMaxMs) spanMaxMs = durationMs;
        }

        SpanRollupSummary drainSpanSummary() {
            if (spanCount == 0) return null;
            var summary = new SpanRollupSummary(spanCount, spanErrors, spanTotalMs,
                    spanMinMs == Long.MAX_VALUE ? 0L : spanMinMs, spanMaxMs);
            spanCount = 0;
            spanErrors = 0;
            spanTotalMs = 0;
            spanMinMs = Long.MAX_VALUE;
            spanMaxMs = 0;
            return summary;
        }

        void recordDelta(CallObservation obs) {
            var now = ZonedDateTime.now();
            callCountDelta++;
            if (obs.isError()) {
                errorCountDelta++;
                lastErrorMessage = truncate(obs.errorMessage());
                recordErrorSample(obs, now);
            } else {
                successCountDelta++;
            }
            totalDurationMsDelta += obs.durationMs();
            minDurationMs = minDurationMs == null ? obs.durationMs() : Math.min(minDurationMs, obs.durationMs());
            maxDurationMs = maxDurationMs == null ? obs.durationMs() : Math.max(maxDurationMs, obs.durationMs());
            outputBytesDelta += Math.max(0, obs.outputBytes());
            inputTokensDelta += Math.max(0L, obs.inputTokens());
            outputTokensDelta += Math.max(0L, obs.outputTokens());
            if (firstCallAt == null) firstCallAt = now;
            lastCallAt = now;
        }

        private void recordErrorSample(CallObservation obs, ZonedDateTime now) {
            var sig = normalizeErrorSignature(obs.errorMessage());
            var existing = errorSamples.get(sig);
            if (existing != null) {
                existing.count = (existing.count == null ? 1L : existing.count) + 1L;
                existing.lastOccurredAt = now;
                existing.errorMessage = truncate(obs.errorMessage());
                return;
            }
            if (errorSamples.size() >= MAX_ERROR_SIGNATURES) return;
            var sample = new HubCallErrorSample();
            sample.signature = sig;
            sample.argsHash = sha256(obs.argumentsJson());
            sample.argsPreview = truncate(obs.argumentsJson());
            sample.errorMessage = truncate(obs.errorMessage());
            sample.firstOccurredAt = now;
            sample.lastOccurredAt = now;
            sample.count = 1L;
            errorSamples.put(sig, sample);
        }

        HubCallRollupDelta drainAuditDelta(boolean terminal) {
            if (callCountDelta == 0 && !terminal) return null;
            List<HubCallErrorSample> samples = errorSamples.isEmpty() ? List.of() : new ArrayList<>(errorSamples.values());
            var delta = new HubCallRollupDelta(
                    rowId, jobId, userId, "sandbox", refId, refId, sessionId, sandboxId,
                    toolName, toolKind, jobTraceId,
                    callCountDelta, successCountDelta, errorCountDelta,
                    totalDurationMsDelta, minDurationMs, maxDurationMs,
                    outputBytesDelta, inputTokensDelta, outputTokensDelta,
                    firstCallAt, lastCallAt, lastErrorMessage, samples, terminal
            );
            // Reset delta counters atomically after snapshot so subsequent flush only adds new calls.
            callCountDelta = 0;
            successCountDelta = 0;
            errorCountDelta = 0;
            totalDurationMsDelta = 0;
            minDurationMs = null;
            maxDurationMs = null;
            outputBytesDelta = 0;
            inputTokensDelta = 0;
            outputTokensDelta = 0;
            firstCallAt = null;
            lastCallAt = null;
            lastErrorMessage = null;
            errorSamples.clear();
            return delta;
        }
    }
}
