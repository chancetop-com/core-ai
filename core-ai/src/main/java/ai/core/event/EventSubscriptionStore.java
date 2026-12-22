package ai.core.event;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * SPI for durable event subscription storage.
 *
 * @author stephen
 */
public interface EventSubscriptionStore {
    EventSubscription insertIfAbsent(EventSubscription subscription);

    Optional<EventSubscription> get(String subscriptionId);

    List<EventSubscription> listActiveForMatching(Instant now, int limit);

    List<EventEnvelope> listCandidateEvents(EventSubscription subscription, Instant now, int limit);

    boolean matchOnceAndCreateDelivery(String subscriptionId, EventEnvelope event, EventDelivery delivery, Instant matchedAt);

    boolean cancel(String subscriptionId, String ownerUserId, Instant at);

    int expireDue(Instant now, int limit);

    List<EventSubscription> list(SubscriberKind subscriberKind, String subscriberId, int limit);

    List<EventSubscription> listActiveByOwner(String ownerUserId, int limit);

    long countActiveByOwner(String ownerUserId);

    long countActiveByTarget(String targetSubjectType, String targetSubjectId);
}
