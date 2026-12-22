package ai.core.event;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Registry mapping subscriber kinds to their concrete {@link EventTriggerSink} implementations.
 *
 * @author stephen
 */
public class EventTriggerSinkRegistry {
    private final Map<SubscriberKind, EventTriggerSink> sinks = new ConcurrentHashMap<>();

    public void register(SubscriberKind kind, EventTriggerSink sink) {
        if (kind == null || sink == null) {
            throw new IllegalArgumentException("subscriber kind and sink must not be null");
        }
        sinks.put(kind, sink);
    }

    public Optional<EventTriggerSink> get(SubscriberKind kind) {
        if (kind == null) return Optional.empty();
        return Optional.ofNullable(sinks.get(kind));
    }
}
