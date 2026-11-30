package ai.core.server.runtime;

import java.time.ZonedDateTime;
import java.util.Map;

/**
 * One pod's runtime watermark sample, written every minute by {@link RuntimeStatsJob}. The collector
 * only writes and the dashboard only reads, so the watermarks can be tracked over time and per replica
 * instead of being visible only in the instant someone opens a page.
 *
 * @author stephen
 */
public class RuntimeSample {
    public String id;

    public String pod;

    public ZonedDateTime collectedAt;

    public Double heapUsedPercent;

    public Long heapUsed;

    public Long heapMax;

    public Long heapBeforeGc;

    public Double heapBeforeGcPercent;

    public Long heapAfterGc;

    public Double heapAfterGcPercent;

    public Long gcId;

    public Long gcAgeMs;

    public Long containerMemory;

    public Long containerMemoryMax;

    public Double containerMemoryPercent;

    public Long rss;

    public Integer sessionsActive;

    public Integer sessionEstimateVersion;

    public Long sessionsEstimatedBytesTotal;

    public Long sessionsEstimatedBytesP50;

    public Long sessionsEstimatedBytesP90;

    public Long sessionsEstimatedBytesP99;

    public Long sessionsEstimatedBytesMax;

    public Long sessionsContextTokensTotal;

    public Long sessionsContextTokensP50;

    public Long sessionsContextTokensP90;

    public Long sessionsInlineImageBytesTotal;

    public Long sessionsIdleSecondsP50;

    public Long sessionsIdleSecondsP90;

    public Map<String, Integer> sessionTurnBucketCounts;

    public Map<String, Long> sessionTurnBucketEstimatedBytes;

    public Map<String, Long> sessionTurnBucketEstimatedBytesP50;

    public Map<String, Long> sessionTurnBucketEstimatedBytesP90;

    public Map<String, Long> sessionTurnBucketContextTokens;

    public Long sessionsCreatedTotal;

    public Long sessionsClosedTotal;

    public Long sessionsIdleEvictedTotal;

    public Integer inFlightTurns;

    public Long turnsSaturated;

    public Long turnsRejected;

    public Integer runsActive;

    public Integer runsQueued;

    public Long runsRejected;

    public Integer sandboxesLive;

    public Long sandboxesRejected;

    public Integer spanIngestDepth;

    public Long spanIngestDropped;

    public Integer claimsLive;

    public Integer directCrsLive;

    public Long createsTotal;

    public Long createsFailedTotal;

    /** G1 Old Gen after the last collection, divided by heap max; the admission primary signal. */
    public Double oldGenPercent;

    /** young / old / concurrent / unknown, so an after-GC value is never confused with a concurrent cycle. */
    public String gcKind;

    public Long gcReclaimedBytes;

    public Long sessionsEstimatedBytesPeakTotal;

    public Long sessionsEstimatedBytesPeakMax;

    public Long sessionsInlineImageBytesPeakTotal;

    /** Ref metadata bytes in conversation state (Design A); store bytes are counted separately. */
    public Long sessionsMediaRefBytesTotal;
}
