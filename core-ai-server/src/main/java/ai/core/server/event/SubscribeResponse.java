package ai.core.server.event;

import ai.core.event.SubscriberKind;
import ai.core.event.SubscriptionMode;
import ai.core.event.SubscriptionState;

import java.time.Instant;
import java.util.List;

/**
 * Response model returned after creating an event subscription.
 *
 * @author stephen
 */
public record SubscribeResponse(
        String subscriptionId,
        SubscriptionState state,
        Instant expiresAt,
        String targetSubjectType,
        String targetSubjectId,
        List<String> eventTypes,
        SubscriptionMode mode,
        boolean matchedImmediately,
        String targetState) {

    public record SubscriberIdentity(
            SubscriberKind kind,
            String subscriberId,
            String ownerUserId,
            String createdByRunId,
            int parentCausalDepth,
            String parentCorrelationId) {

        public static SubscriberIdentity forSession(String sessionId, String ownerUserId) {
            return new SubscriberIdentity(SubscriberKind.SESSION, sessionId, ownerUserId, null, 0, null);
        }

        public static SubscriberIdentity forAgent(String agentId, String ownerUserId, String createdByRunId) {
            return new SubscriberIdentity(SubscriberKind.AGENT, agentId, ownerUserId, createdByRunId, 0, null);
        }
    }
}
