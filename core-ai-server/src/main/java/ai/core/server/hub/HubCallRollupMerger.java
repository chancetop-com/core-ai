package ai.core.server.hub;

import ai.core.server.domain.HubCall;
import ai.core.server.domain.HubCallErrorSample;

import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Pure incremental merger for aggregated {@code hub_calls} job rollup rows (D3 / B-4),
 * accumulating counters, min/max/avg latency, bounded deduplicated error samples, and
 * keeping {@code success=null} while the job is still running.
 *
 * @author stephen
 */
final class HubCallRollupMerger {
    private static final int MAX_ERROR_SAMPLES = 10;
    private static final int MAX_ERROR_SUMMARY_LEN = 512;

    static HubCall merge(HubCall existing, HubCallRollupDelta delta) {
        var merged = existing != null ? existing : createBase(delta);
        merged.aggregated = Boolean.TRUE;
        merged.jobId = delta.jobId();
        if (delta.jobTraceId() != null && !delta.jobTraceId().isBlank()) {
            merged.jobTraceId = delta.jobTraceId();
        }
        accumulateCounters(merged, delta);
        updateBounds(merged, delta);
        merged.errorSamples = mergeErrorSamples(merged.errorSamples, delta.errorSamples());
        updateErrorAndStatus(merged, delta);
        return merged;
    }

    private static HubCall createBase(HubCallRollupDelta delta) {
        var base = new HubCall();
        base.id = delta.id();
        base.kind = HubCallAuditService.KIND_SANDBOX_TOOL;
        base.userId = delta.userId();
        base.source = delta.source() == null || delta.source().isBlank() ? "sandbox" : delta.source();
        base.target = delta.target();
        base.refId = delta.refId();
        base.group = delta.sessionId();
        base.name = delta.toolName();
        base.sandboxId = delta.sandboxId();
        base.toolKind = delta.toolKind();
        base.sessionId = delta.sessionId();
        base.taskId = delta.jobId();
        base.createdAt = delta.firstCallAt() != null ? delta.firstCallAt() : ZonedDateTime.now();
        base.aggregated = Boolean.TRUE;
        base.jobId = delta.jobId();
        base.callCount = 0L;
        base.successCount = 0L;
        base.errorCount = 0L;
        base.durationMs = 0L;
        base.outputBytes = 0;
        base.inputTokens = 0L;
        base.outputTokens = 0L;
        return base;
    }

    private static void accumulateCounters(HubCall merged, HubCallRollupDelta delta) {
        long totalCalls = safeLong(merged.callCount) + delta.callCountDelta();
        long totalDuration = safeLong(merged.durationMs) + delta.totalDurationMsDelta();
        long totalOutputBytes = Math.min(Integer.MAX_VALUE, safeLong(merged.outputBytes) + delta.outputBytesDelta());
        long totalInputTokens = safeLong(merged.inputTokens) + delta.inputTokensDelta();
        long totalOutputTokens = safeLong(merged.outputTokens) + delta.outputTokensDelta();

        merged.callCount = totalCalls;
        merged.successCount = safeLong(merged.successCount) + delta.successCountDelta();
        merged.errorCount = safeLong(merged.errorCount) + delta.errorCountDelta();
        merged.durationMs = totalDuration;
        merged.outputBytes = (int) totalOutputBytes;
        merged.inputTokens = totalInputTokens > 0 ? totalInputTokens : null;
        merged.outputTokens = totalOutputTokens > 0 ? totalOutputTokens : null;
        merged.avgDurationMs = totalCalls > 0 ? totalDuration / totalCalls : 0L;
    }

    private static void updateBounds(HubCall merged, HubCallRollupDelta delta) {
        if (delta.minDurationMs() != null) {
            merged.minDurationMs = merged.minDurationMs == null
                    ? delta.minDurationMs()
                    : Math.min(merged.minDurationMs, delta.minDurationMs());
        }
        if (delta.maxDurationMs() != null) {
            merged.maxDurationMs = merged.maxDurationMs == null
                    ? delta.maxDurationMs()
                    : Math.max(merged.maxDurationMs, delta.maxDurationMs());
        }
        if (delta.firstCallAt() != null && (merged.firstCallAt == null || delta.firstCallAt().isBefore(merged.firstCallAt))) {
            merged.firstCallAt = delta.firstCallAt();
        }
        if (delta.lastCallAt() != null && (merged.lastCallAt == null || delta.lastCallAt().isAfter(merged.lastCallAt))) {
            merged.lastCallAt = delta.lastCallAt();
        }
    }

    private static void updateErrorAndStatus(HubCall merged, HubCallRollupDelta delta) {
        long totalErrors = safeLong(merged.errorCount);
        if (delta.lastErrorMessage() != null && !delta.lastErrorMessage().isBlank()) {
            var summary = totalErrors + " error(s), latest: " + delta.lastErrorMessage();
            merged.errorMessage = summary.length() <= MAX_ERROR_SUMMARY_LEN ? summary : summary.substring(0, MAX_ERROR_SUMMARY_LEN);
        }
        if (delta.terminal()) {
            merged.success = totalErrors == 0;
            merged.isError = totalErrors > 0;
        } else {
            merged.success = null;
            merged.isError = totalErrors > 0 ? Boolean.TRUE : null;
        }
    }

    private static List<HubCallErrorSample> mergeErrorSamples(List<HubCallErrorSample> existing, List<HubCallErrorSample> incoming) {
        if ((existing == null || existing.isEmpty()) && (incoming == null || incoming.isEmpty())) {
            return null;
        }
        var bySig = new LinkedHashMap<String, HubCallErrorSample>();
        seedSamples(bySig, existing);
        if (incoming != null) {
            for (var sample : incoming) {
                mergeSample(bySig, sample);
            }
        }
        return new ArrayList<>(bySig.values());
    }

    private static void seedSamples(Map<String, HubCallErrorSample> bySig, List<HubCallErrorSample> existing) {
        if (existing == null) return;
        for (var sample : existing) {
            if (sample != null && sample.signature != null) {
                bySig.put(sample.signature, copySample(sample));
            }
        }
    }

    private static void mergeSample(Map<String, HubCallErrorSample> bySig, HubCallErrorSample sample) {
        if (sample == null || sample.signature == null) return;
        var prev = bySig.get(sample.signature);
        if (prev == null) {
            if (bySig.size() < MAX_ERROR_SAMPLES) bySig.put(sample.signature, copySample(sample));
            return;
        }
        prev.count = safeLong(prev.count) + safeLong(sample.count);
        if (sample.lastOccurredAt != null && (prev.lastOccurredAt == null || sample.lastOccurredAt.isAfter(prev.lastOccurredAt))) {
            prev.lastOccurredAt = sample.lastOccurredAt;
        }
        if (sample.errorMessage != null) prev.errorMessage = sample.errorMessage;
    }

    private static HubCallErrorSample copySample(HubCallErrorSample src) {
        var copy = new HubCallErrorSample();
        copy.signature = src.signature;
        copy.argsHash = src.argsHash;
        copy.argsPreview = src.argsPreview;
        copy.errorMessage = src.errorMessage;
        copy.firstOccurredAt = src.firstOccurredAt;
        copy.lastOccurredAt = src.lastOccurredAt;
        copy.count = src.count;
        return copy;
    }

    private static long safeLong(Number n) {
        return n == null ? 0L : n.longValue();
    }

    private HubCallRollupMerger() {
    }
}
