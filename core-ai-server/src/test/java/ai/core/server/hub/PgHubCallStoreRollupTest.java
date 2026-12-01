package ai.core.server.hub;

import ai.core.server.domain.HubCall;
import ai.core.server.domain.HubCallErrorSample;
import org.junit.jupiter.api.Test;

import java.time.ZonedDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Verifies {@link PgHubCallStore#mergeRollup(HubCall, HubCallRollupDelta)} incremental accumulation
 * across pod restarts, running {@code success=NULL} semantics, and deduplicated error sample merging.
 *
 * @author stephen
 */
class PgHubCallStoreRollupTest {
    @Test
    void mergeRollupAccumulatesDeltasAndPreservesNullSuccessUntilTerminal() {
        var t1 = ZonedDateTime.now().minusMinutes(5);
        var t2 = ZonedDateTime.now();

        var err1 = new HubCallErrorSample();
        err1.signature = "rate limit <n>";
        err1.errorMessage = "rate limit 429";
        err1.firstOccurredAt = t1;
        err1.lastOccurredAt = t1;
        err1.count = 2L;

        var delta1 = new HubCallRollupDelta(
                "rollup:st-1:update_dataset_record", "st-1", "u-1", "sandbox", "ds-1", "ds-1",
                "sess-1", "sb-1", "update_dataset_record", "dataset", "trace-job-1",
                1500L, 1498L, 2L, 45_000L, 10L, 250L, 96_000L, 0L, 0L,
                t1, t1, "rate limit 429", List.of(err1), false
        );

        var afterPod1 = PgHubCallStore.mergeRollup(null, delta1);
        assertEquals(1500L, afterPod1.callCount);
        assertEquals(1498L, afterPod1.successCount);
        assertEquals(2L, afterPod1.errorCount);
        assertNull(afterPod1.success, "running rollup must have success=NULL");
        assertEquals(Boolean.TRUE, afterPod1.aggregated);
        assertEquals("trace-job-1", afterPod1.jobTraceId);

        // Pod 2 restarts with fresh counters and flushes final delta
        var err2 = new HubCallErrorSample();
        err2.signature = "rate limit <n>";
        err2.errorMessage = "rate limit 429 again";
        err2.firstOccurredAt = t2;
        err2.lastOccurredAt = t2;
        err2.count = 1L;

        var delta2 = new HubCallRollupDelta(
                "rollup:st-1:update_dataset_record", "st-1", "u-1", "sandbox", "ds-1", "ds-1",
                "sess-1", "sb-1", "update_dataset_record", "dataset", "trace-job-2",
                2500L, 2499L, 1L, 75_000L, 5L, 400L, 128_000L, 0L, 0L,
                t2, t2, "rate limit 429 again", List.of(err2), true
        );

        var finalized = PgHubCallStore.mergeRollup(afterPod1, delta2);
        assertEquals(4000L, finalized.callCount);
        assertEquals(3997L, finalized.successCount);
        assertEquals(3L, finalized.errorCount);
        assertEquals(120_000L, finalized.durationMs);
        assertEquals(5L, finalized.minDurationMs);
        assertEquals(400L, finalized.maxDurationMs);
        assertEquals(30L, finalized.avgDurationMs);
        assertEquals(Boolean.FALSE, finalized.success);
        assertEquals(Boolean.TRUE, finalized.isError);
        assertEquals(1, finalized.errorSamples.size());
        assertEquals(3L, finalized.errorSamples.getFirst().count);
        assertEquals(t1, finalized.errorSamples.getFirst().firstOccurredAt);
        assertEquals(t2, finalized.errorSamples.getFirst().lastOccurredAt);
        assertTrue(finalized.errorMessage.contains("3 error(s)"));
    }
}
