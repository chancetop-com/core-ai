package ai.core.event;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Trigger context passed to an {@link EventTriggerSink} when dispatching a matched delivery.
 *
 * @author stephen
 */
public record EventTrigger(
        String deliveryId,
        EventSubscription subscription,
        EventEnvelope event,
        String renderedPrompt,
        Map<String, String> metadata) {

    public EventTrigger {
        metadata = metadata == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(metadata));
    }
}
