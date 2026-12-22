package ai.core.event;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Pure predicate matching an {@link EventEnvelope} against subscribed event types and whitelisted filter fields.
 *
 * @author stephen
 */
public record EventFilter(List<String> eventTypes, Map<String, List<String>> filter) {

    public static EventFilter forTypes(List<String> eventTypes) {
        return new EventFilter(eventTypes, Map.of());
    }

    public static boolean matchesEventType(List<String> patterns, String eventType) {
        if (patterns == null || eventType == null || patterns.isEmpty() || eventType.isBlank()) {
            return false;
        }
        for (var pattern : patterns) {
            if (pattern == null || pattern.isBlank()) continue;
            if (pattern.equals(eventType)) return true;
            if (pattern.endsWith(".*")) {
                var prefix = pattern.substring(0, pattern.length() - 1);
                if (eventType.startsWith(prefix)) return true;
            }
        }
        return false;
    }

    public EventFilter {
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

    public boolean matches(EventEnvelope event) {
        if (event == null) return false;
        if (!matchesEventType(eventTypes, event.type())) return false;
        if (filter.isEmpty()) return true;
        for (var entry : filter.entrySet()) {
            var allowed = entry.getValue();
            if (allowed == null || allowed.isEmpty()) continue;
            var key = entry.getKey();
            var actualObj = event.payload().get(key);
            if (actualObj == null) {
                actualObj = event.attributes().get(key);
            }
            if (actualObj == null) return false;
            var actual = String.valueOf(actualObj);
            if (!matchesValue(key, actual, allowed)) return false;
        }
        return true;
    }

    public void validate(EventCatalog catalog, String subjectType) {
        if (eventTypes.isEmpty()) {
            throw new IllegalArgumentException("eventTypes must not be empty");
        }
        for (var pattern : eventTypes) {
            boolean ok = subjectType != null
                    ? catalog.isSubscribableForSubject(subjectType, pattern)
                    : catalog.isSubscribableTypeOrPrefix(pattern);
            if (!ok) {
                throw new IllegalArgumentException("unsupported event type: " + pattern);
            }
        }
        catalog.validateFilter(eventTypes, filter);
    }

    private boolean matchesValue(String key, String actual, List<String> allowed) {
        boolean normalizeLower = EventCatalog.FILTER_OUTCOME.equals(key);
        var normalizedActual = normalizeLower ? actual.toLowerCase(Locale.ROOT) : actual;
        for (var candidate : allowed) {
            if (candidate == null) continue;
            var normalizedCandidate = normalizeLower ? candidate.toLowerCase(Locale.ROOT) : candidate;
            if (normalizedActual.equals(normalizedCandidate)) return true;
        }
        return false;
    }
}
