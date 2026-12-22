package ai.core.event;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Registry of known event type descriptors, filter field whitelists, and namespace rules.
 *
 * @author stephen
 */
public class EventCatalog {
    public static final String FILTER_OUTCOME = "outcome";
    public static final String FILTER_NAME = "name";
    public static final String FILTER_TOOL_NAME = "toolName";
    public static final String FILTER_WAITING_KIND = "waitingKind";
    public static final String FILTER_STATE = "state";
    private static final String DEFAULT_RETENTION = "default";
    private static final String DEFAULT_RATE_LIMIT = "low_freq";
    private static final String EMITTER_AGENT_RUN = "AgentRunLifecycleTransitions";

    public static EventCatalog defaultCatalog() {
        var catalog = new EventCatalog();
        catalog.register(new EventTypeDescriptor(
                EventTypes.AGENT_RUN_STARTED, EventTypes.DEFAULT_SCHEMA_VERSION, EventTypes.SUBJECT_AGENT_RUN,
                PayloadTrust.RUNTIME_FACT, Set.of(), true, DEFAULT_RETENTION, DEFAULT_RATE_LIMIT,
                EventTypes.AGENT_RUN_STARTED, EMITTER_AGENT_RUN));
        catalog.register(new EventTypeDescriptor(
                EventTypes.AGENT_RUN_ENDED, EventTypes.DEFAULT_SCHEMA_VERSION, EventTypes.SUBJECT_AGENT_RUN,
                PayloadTrust.UNTRUSTED, Set.of(FILTER_OUTCOME), true, DEFAULT_RETENTION, DEFAULT_RATE_LIMIT,
                EventTypes.AGENT_RUN_ENDED, EMITTER_AGENT_RUN));
        catalog.register(new EventTypeDescriptor(
                EventTypes.AGENT_RUN_WAITING_FOR_INPUT, EventTypes.DEFAULT_SCHEMA_VERSION, EventTypes.SUBJECT_AGENT_RUN,
                PayloadTrust.UNTRUSTED, Set.of(FILTER_WAITING_KIND), true, DEFAULT_RETENTION, DEFAULT_RATE_LIMIT,
                EventTypes.AGENT_RUN_WAITING_FOR_INPUT, EMITTER_AGENT_RUN));
        catalog.register(new EventTypeDescriptor(
                EventTypes.AGENT_RUN_CUSTOM_MILESTONE, EventTypes.DEFAULT_SCHEMA_VERSION, EventTypes.SUBJECT_AGENT_RUN,
                PayloadTrust.UNTRUSTED, Set.of(FILTER_NAME), true, DEFAULT_RETENTION, DEFAULT_RATE_LIMIT,
                EventTypes.AGENT_RUN_CUSTOM_MILESTONE, EMITTER_AGENT_RUN));
        catalog.register(new EventTypeDescriptor(
                EventTypes.AGENT_RUN_TOOL_FAILED, EventTypes.DEFAULT_SCHEMA_VERSION, EventTypes.SUBJECT_AGENT_RUN,
                PayloadTrust.UNTRUSTED, Set.of(FILTER_TOOL_NAME), true, DEFAULT_RETENTION, DEFAULT_RATE_LIMIT,
                EventTypes.AGENT_RUN_TOOL_FAILED, EMITTER_AGENT_RUN));
        catalog.register(new EventTypeDescriptor(
                EventTypes.AGENT_RUN_STEP_COMPLETED, EventTypes.DEFAULT_SCHEMA_VERSION, EventTypes.SUBJECT_AGENT_RUN,
                PayloadTrust.RUNTIME_FACT, Set.of(), true, DEFAULT_RETENTION, DEFAULT_RATE_LIMIT,
                EventTypes.AGENT_RUN_STEP_COMPLETED, EMITTER_AGENT_RUN));
        catalog.register(new EventTypeDescriptor(
                EventTypes.AGENT_RUN_STATE_CHANGED, EventTypes.DEFAULT_SCHEMA_VERSION, EventTypes.SUBJECT_AGENT_RUN,
                PayloadTrust.RUNTIME_FACT, Set.of(FILTER_STATE), true, DEFAULT_RETENTION, DEFAULT_RATE_LIMIT,
                EventTypes.AGENT_RUN_STATE_CHANGED, EMITTER_AGENT_RUN));
        catalog.register(new EventTypeDescriptor(
                EventTypes.AGENT_RUN_CANCEL_REQUESTED, EventTypes.DEFAULT_SCHEMA_VERSION, EventTypes.SUBJECT_AGENT_RUN,
                PayloadTrust.RUNTIME_FACT, Set.of(), true, DEFAULT_RETENTION, DEFAULT_RATE_LIMIT,
                EventTypes.AGENT_RUN_CANCEL_REQUESTED, EMITTER_AGENT_RUN));
        return catalog;
    }

    private final Map<String, EventTypeDescriptor> descriptors = new ConcurrentHashMap<>();

    public void register(EventTypeDescriptor descriptor) {
        if (descriptor == null || descriptor.type() == null || descriptor.type().isBlank()) {
            throw new IllegalArgumentException("event type descriptor requires a non-blank type");
        }
        descriptors.put(descriptor.type(), descriptor);
    }

    public Optional<EventTypeDescriptor> get(String type) {
        if (type == null) return Optional.empty();
        return Optional.ofNullable(descriptors.get(type));
    }

    public boolean isSubscribableTypeOrPrefix(String pattern) {
        if (pattern == null || pattern.isBlank()) return false;
        if (pattern.endsWith(".*")) {
            var prefix = pattern.substring(0, pattern.length() - 1);
            return descriptors.values().stream()
                    .anyMatch(d -> d.subscribable() && d.type().startsWith(prefix));
        }
        var descriptor = descriptors.get(pattern);
        return descriptor != null && descriptor.subscribable();
    }

    public boolean isSubscribableForSubject(String subjectType, String pattern) {
        if (subjectType == null || pattern == null || pattern.isBlank()) return false;
        if (pattern.endsWith(".*")) {
            var prefix = pattern.substring(0, pattern.length() - 1);
            return descriptors.values().stream()
                    .anyMatch(d -> d.subscribable()
                            && subjectType.equals(d.subjectType())
                            && d.type().startsWith(prefix));
        }
        var descriptor = descriptors.get(pattern);
        return descriptor != null && descriptor.subscribable() && subjectType.equals(descriptor.subjectType());
    }

    public Set<String> allowedFilterFields(List<String> eventTypePatterns) {
        var allowed = new LinkedHashSet<String>();
        if (eventTypePatterns == null) return allowed;
        for (var pattern : eventTypePatterns) {
            if (pattern == null) continue;
            if (pattern.endsWith(".*")) {
                var prefix = pattern.substring(0, pattern.length() - 1);
                for (var descriptor : descriptors.values()) {
                    if (descriptor.subscribable() && descriptor.type().startsWith(prefix)) {
                        allowed.addAll(descriptor.filterFields());
                    }
                }
            } else {
                var descriptor = descriptors.get(pattern);
                if (descriptor != null && descriptor.subscribable()) {
                    allowed.addAll(descriptor.filterFields());
                }
            }
        }
        return allowed;
    }

    public void validateFilter(List<String> eventTypePatterns, Map<String, List<String>> filter) {
        if (filter == null || filter.isEmpty()) return;
        var allowedFields = allowedFilterFields(eventTypePatterns);
        for (var entry : filter.entrySet()) {
            var key = entry.getKey();
            if (key == null || key.isBlank() || !allowedFields.contains(key)) {
                throw new IllegalArgumentException("unsupported filter field: " + key);
            }
            var values = entry.getValue();
            if (values == null || values.isEmpty()) continue;
            if (FILTER_OUTCOME.equals(key)) {
                for (var value : values) {
                    if (value == null || !EventTypes.KNOWN_TERMINAL_OUTCOMES.contains(value.toLowerCase(Locale.ROOT))) {
                        throw new IllegalArgumentException("unsupported outcome filter value: " + value);
                    }
                }
            }
        }
    }
}
