package ai.core.server.run;

import ai.core.server.domain.OutcomeGuardStatus;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAdder;

/**
 * @author Lim Chen
 */
public class RunHarnessCounters {
    private final LongAdder hits = new LongAdder();
    private final LongAdder retries = new LongAdder();
    private final Map<String, LongAdder> verdicts = new ConcurrentHashMap<>();

    public void recordHit() {
        hits.increment();
    }

    public void recordOutcome(OutcomeGuardStatus status, int schemaRetries) {
        if (status != null) verdicts.computeIfAbsent(status.name(), ignored -> new LongAdder()).increment();
        retries.add(schemaRetries);
    }

    public long idempotencyHits() {
        return hits.sum();
    }

    public long schemaRetries() {
        return retries.sum();
    }

    public Map<String, Long> verdicts() {
        var counts = new HashMap<String, Long>();
        verdicts.forEach((key, count) -> counts.put(key, count.sum()));
        return Map.copyOf(counts);
    }
}
