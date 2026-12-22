package ai.core.api.server.runtime;

import core.framework.api.json.Property;

import java.util.Map;

/**
 * Per-pod runtime snapshot plus the cross-pod sandbox fleet view (the fleet numbers are read from
 * the sandbox manager's own tracking, so a pod only reports what it can still see).
 *
 * @author stephen
 */
public class RuntimeStatsView {
    @Property(name = "pod")
    public String pod;

    @Property(name = "uptime_seconds")
    public Long uptimeSeconds;

    @Property(name = "memory")
    public MemoryStats memory;

    @Property(name = "sessions")
    public SessionStats sessions;

    @Property(name = "turns")
    public TurnStats turns;

    @Property(name = "runs")
    public RunStats runs;

    @Property(name = "sandbox")
    public SandboxStats sandbox;

    @Property(name = "sandbox_fleet")
    public SandboxFleetStats sandboxFleet;

    @Property(name = "span_ingest")
    public SpanIngestStats spanIngest;

    @Property(name = "sse")
    public SseStats sse;

    public static class MemoryStats {
        @Property(name = "heap_used")
        public Long heapUsed;

        @Property(name = "heap_max")
        public Long heapMax;

        @Property(name = "heap_used_percent")
        public Double heapUsedPercent;

        @Property(name = "heap_before_gc")
        public Long heapBeforeGc;

        @Property(name = "heap_before_gc_percent")
        public Double heapBeforeGcPercent;

        @Property(name = "heap_after_gc")
        public Long heapAfterGc;

        @Property(name = "heap_after_gc_percent")
        public Double heapAfterGcPercent;

        @Property(name = "gc_id")
        public Long gcId;

        @Property(name = "gc_age_ms")
        public Long gcAgeMs;

        @Property(name = "container_memory")
        public Long containerMemory;

        @Property(name = "container_memory_max")
        public Long containerMemoryMax;

        @Property(name = "container_memory_percent")
        public Double containerMemoryPercent;

        @Property(name = "rss")
        public Long rss;

        /** G1 Old Gen used / heap max: the retained-pressure signal admission reads. */
        @Property(name = "old_gen")
        public Long oldGen;

        @Property(name = "old_gen_percent")
        public Double oldGenPercent;

        @Property(name = "gc_kind")
        public String gcKind;

        @Property(name = "gc_reclaimed_bytes")
        public Long gcReclaimedBytes;
    }

    public static class SessionStats {
        @Property(name = "active")
        public Integer active;

        @Property(name = "max")
        public Integer max;

        @Property(name = "estimate_version")
        public Integer estimateVersion;

        @Property(name = "estimated_bytes_total")
        public Long estimatedBytesTotal;

        @Property(name = "estimated_bytes_p50")
        public Long estimatedBytesP50;

        @Property(name = "estimated_bytes_p90")
        public Long estimatedBytesP90;

        @Property(name = "estimated_bytes_p99")
        public Long estimatedBytesP99;

        @Property(name = "estimated_bytes_max")
        public Long estimatedBytesMax;

        @Property(name = "context_tokens_total")
        public Long contextTokensTotal;

        @Property(name = "context_tokens_p50")
        public Long contextTokensP50;

        @Property(name = "context_tokens_p90")
        public Long contextTokensP90;

        @Property(name = "inline_image_bytes_total")
        public Long inlineImageBytesTotal;

        @Property(name = "estimated_bytes_peak_total")
        public Long estimatedBytesPeakTotal;

        @Property(name = "estimated_bytes_peak_max")
        public Long estimatedBytesPeakMax;

        @Property(name = "inline_image_bytes_peak_total")
        public Long inlineImageBytesPeakTotal;

        @Property(name = "media_ref_bytes_total")
        public Long mediaRefBytesTotal;

        @Property(name = "idle_seconds_p50")
        public Long idleSecondsP50;

        @Property(name = "idle_seconds_p90")
        public Long idleSecondsP90;

        @Property(name = "turn_bucket_counts")
        public Map<String, Integer> turnBucketCounts;

        @Property(name = "turn_bucket_estimated_bytes")
        public Map<String, Long> turnBucketEstimatedBytes;

        @Property(name = "turn_bucket_estimated_bytes_p50")
        public Map<String, Long> turnBucketEstimatedBytesP50;

        @Property(name = "turn_bucket_estimated_bytes_p90")
        public Map<String, Long> turnBucketEstimatedBytesP90;

        @Property(name = "turn_bucket_context_tokens")
        public Map<String, Long> turnBucketContextTokens;

        @Property(name = "created_total")
        public Long createdTotal;

        @Property(name = "closed_total")
        public Long closedTotal;

        @Property(name = "idle_evicted_total")
        public Long idleEvictedTotal;
    }

    public static class TurnStats {
        @Property(name = "in_flight")
        public Integer inFlight;

        @Property(name = "max")
        public Integer max;

        @Property(name = "rejected_total")
        public Long rejectedTotal;

        @Property(name = "saturated_total")
        public Long saturatedTotal;
    }

    public static class RunStats {
        @Property(name = "active")
        public Integer active;

        @Property(name = "queued")
        public Integer queued;

        @Property(name = "max_queue")
        public Integer maxQueue;

        @Property(name = "max_concurrent")
        public Integer maxConcurrent;

        @Property(name = "idempotency_hit_total")
        public Long idempotencyHitTotal;

        @Property(name = "outcome_guard_verdicts")
        public Map<String, Long> outcomeGuardVerdicts;

        @Property(name = "json_schema_guard_retry_total")
        public Long jsonSchemaGuardRetryTotal;

        @Property(name = "rejected_total")
        public Long rejectedTotal;
    }

    public static class SandboxStats {
        @Property(name = "live")
        public Integer live;

        @Property(name = "max")
        public Integer max;

        @Property(name = "rejected_total")
        public Long rejectedTotal;

        @Property(name = "evicted_total")
        public Long evictedTotal;
    }

    public static class SandboxFleetStats {
        @Property(name = "live_by_kind")
        public Map<String, Integer> liveByKind;

        @Property(name = "live_by_user")
        public Map<String, Integer> liveByUser;

        @Property(name = "claims_live")
        public Integer claimsLive;

        @Property(name = "direct_crs_live")
        public Integer directCrsLive;

        @Property(name = "oldest_claim_age_seconds")
        public Long oldestClaimAgeSeconds;

        @Property(name = "oldest_cr_age_seconds")
        public Long oldestCrAgeSeconds;

        @Property(name = "creates_total")
        public Long createsTotal;

        @Property(name = "creates_failed_total")
        public Long createsFailedTotal;

        @Property(name = "last_create_ms")
        public Long lastCreateMs;
    }

    public static class SpanIngestStats {
        @Property(name = "queue_depth")
        public Integer queueDepth;

        @Property(name = "capacity")
        public Integer capacity;

        @Property(name = "queue_bytes")
        public Long queueBytes;

        @Property(name = "capacity_bytes")
        public Long capacityBytes;

        @Property(name = "dropped_total")
        public Long droppedTotal;

        @Property(name = "dropped_bytes")
        public Long droppedBytes;

        @Property(name = "dropped_oversize")
        public Long droppedOversize;

        @Property(name = "buffer_depth")
        public Integer bufferDepth;

        @Property(name = "buffer_bytes")
        public Long bufferBytes;

        @Property(name = "buffer_rejected_total")
        public Long bufferRejectedTotal;

        @Property(name = "buffer_failed_total")
        public Long bufferFailedTotal;
    }

    public static class SseStats {
        @Property(name = "buffered_bytes")
        public Long bufferedBytes;

        @Property(name = "buffered_events")
        public Long bufferedEvents;

        @Property(name = "dropped_total")
        public Long droppedTotal;
    }
}
