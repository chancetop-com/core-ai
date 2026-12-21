package ai.core.event;

import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Persistent subscription intent binding a subscriber to a target subject's events.
 *
 * @author stephen
 */
public record EventSubscription(
        String subscriptionId,
        SubscriberKind subscriberKind,
        String subscriberId,
        String ownerUserId,
        String targetSubjectType,
        String targetSubjectId,
        List<String> eventTypes,
        Map<String, List<String>> filter,
        SubscriptionMode mode,
        String instruction,
        String originalTask,
        boolean notifyOnExpiry,
        SubscriptionState state,
        int causationDepth,
        String rootCorrelationId,
        long afterSeq,
        long lastMatchedSeq,
        String idempotencyKey,
        String createdByRunId,
        String matchedEventId,
        Instant matchedAt,
        Instant createdAt,
        Instant expiresAt,
        Instant updatedAt) {

    public EventSubscription {
        eventTypes = eventTypes == null ? List.of() : List.copyOf(eventTypes);
        if (filter == null || filter.isEmpty()) {
            filter = Map.of();
        } else {
            var copy = new LinkedHashMap<String, List<String>>();
            for (var entry : filter.entrySet()) {
                copy.put(entry.getKey(), entry.getValue() == null ? List.of() : List.copyOf(entry.getValue()));
            }
            filter = Collections.unmodifiableMap(copy);
        }
    }

    public EventFilter toEventFilter() {
        return new EventFilter(eventTypes, filter);
    }
}
