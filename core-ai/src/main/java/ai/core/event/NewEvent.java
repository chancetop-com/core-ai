package ai.core.event;

import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Input value for appending a new event to an {@link EventStore}.
 *
 * @author stephen
 */
public record NewEvent(
        String type,
        String subjectType,
        String subjectId,
        String dedupeKey,
        int schemaVersion,
        Instant occurredAt,
        Map<String, Object> payload,
        Map<String, String> attributes,
        int causalDepth,
        String rootCorrelationId) {

    public static NewEvent of(String type, String subjectType, String subjectId, String dedupeKey,
                              Instant occurredAt, Map<String, Object> payload) {
        return new NewEvent(type, subjectType, subjectId, dedupeKey, EventTypes.DEFAULT_SCHEMA_VERSION,
                occurredAt, payload, Map.of(), 0, null);
    }

    public NewEvent {
        payload = payload == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(payload));
        attributes = attributes == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(attributes));
    }
}
