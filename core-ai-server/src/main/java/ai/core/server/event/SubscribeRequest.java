package ai.core.server.event;

import ai.core.event.SubscriptionMode;

import java.util.List;
import java.util.Map;

/**
 * Request model for creating an event subscription.
 *
 * @author stephen
 */
public record SubscribeRequest(
        String targetSubjectType,
        String targetSubjectId,
        List<String> eventTypes,
        Map<String, List<String>> filter,
        SubscriptionMode mode,
        String instruction,
        String originalTask,
        boolean fromNow,
        boolean notifyOnExpiry,
        Long expiresInSeconds,
        String idempotencyKey) {
}
