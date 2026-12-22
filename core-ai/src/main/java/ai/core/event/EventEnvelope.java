package ai.core.event;

import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Immutable lifecycle event envelope emitted by the runtime.
 *
 * @author stephen
 */
public record EventEnvelope(
        String eventId,
        String type,
        String subjectType,
        String subjectId,
        long subjectSeq,
        String dedupeKey,
        int schemaVersion,
        Instant occurredAt,
        Map<String, Object> payload,
        Map<String, String> attributes,
        int causalDepth,
        String rootCorrelationId) {

    public EventEnvelope {
        payload = payload == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(payload));
        attributes = attributes == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(attributes));
    }
}
