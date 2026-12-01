package ai.core.server.hub;

import ai.core.server.domain.HubCallErrorSample;

import java.time.ZonedDateTime;
import java.util.List;

/**
 * Incremental delta for one {@code (jobId, toolName)} aggregated {@code hub_calls} audit row (D3 / B-4).
 * Each flush commits only the delta since the previous flush so a server pod restart never resets
 * accumulated counts to zero.
 *
 * @author stephen
 */
public record HubCallRollupDelta(
        String id,
        String jobId,
        String userId,
        String source,
        String target,
        String refId,
        String sessionId,
        String sandboxId,
        String toolName,
        String toolKind,
        String jobTraceId,
        long callCountDelta,
        long successCountDelta,
        long errorCountDelta,
        long totalDurationMsDelta,
        Long minDurationMs,
        Long maxDurationMs,
        long outputBytesDelta,
        long inputTokensDelta,
        long outputTokensDelta,
        ZonedDateTime firstCallAt,
        ZonedDateTime lastCallAt,
        String lastErrorMessage,
        List<HubCallErrorSample> errorSamples,
        boolean terminal
) {
}
