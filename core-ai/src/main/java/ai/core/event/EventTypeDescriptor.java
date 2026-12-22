package ai.core.event;

import java.util.Set;

/**
 * Metadata descriptor registered in {@link EventCatalog} for an event type.
 *
 * @author stephen
 */
public record EventTypeDescriptor(
        String type,
        int schemaVersion,
        String subjectType,
        PayloadTrust payloadTrust,
        Set<String> filterFields,
        boolean subscribable,
        String retentionClass,
        String rateLimitClass,
        String summaryRendererKey,
        String emitter) {

    public EventTypeDescriptor {
        filterFields = filterFields == null ? Set.of() : Set.copyOf(filterFields);
    }
}
