package ai.core.event;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Package-private in-memory delivery store backing {@link InMemoryEventSubscriptionRuntime}.
 *
 * @author stephen
 */
final class InMemoryEventDeliveryStore implements EventDeliveryStore {
    static String pairKey(String subscriptionId, String eventId) {
        return subscriptionId + ":" + eventId;
    }

    static EventDelivery withState(EventDelivery d, DeliveryState state, String error) {
        return new EventDelivery(
                d.deliveryId(), d.subscriptionId(), d.eventId(), d.eventSubjectSeq(),
                state, d.attempts(), d.rootCorrelationId(), d.causalDepth(),
                d.availableAt(), null, null, d.triggerKind(), d.triggerRef(),
                d.consumedAt(), d.enqueuedAt(), error, d.createdAt(), d.dispatchedAt());
    }

    private final Object monitor;
    private final Map<String, EventSubscription> subscriptionsById;
    private final Map<String, EventDelivery> deliveriesById = new LinkedHashMap<>();
    private final Map<String, EventDelivery> deliveriesByPair = new LinkedHashMap<>();

    InMemoryEventDeliveryStore(Object monitor, Map<String, EventSubscription> subscriptionsById) {
        this.monitor = monitor;
        this.subscriptionsById = subscriptionsById;
    }

    boolean containsPair(String subscriptionId, String eventId) {
        return deliveriesByPair.containsKey(pairKey(subscriptionId, eventId));
    }

    boolean hasUnconsumed(String subscriptionId) {
        return deliveriesById.values().stream()
                .anyMatch(d -> d.subscriptionId().equals(subscriptionId)
                        && (d.state() == DeliveryState.PENDING
                        || d.state() == DeliveryState.SENDING
                        || d.state() == DeliveryState.DISPATCHED && d.consumedAt() == null));
    }

    void cancelUnconsumed(String subscriptionId) {
        for (var d : List.copyOf(deliveriesById.values())) {
            if (!d.subscriptionId().equals(subscriptionId)) continue;
            if (d.state() == DeliveryState.PENDING || d.state() == DeliveryState.DISPATCHED && d.consumedAt() == null) {
                save(withState(d, DeliveryState.CANCELLED, d.lastError()));
            }
        }
    }

    void save(EventDelivery delivery) {
        deliveriesById.put(delivery.deliveryId(), delivery);
        deliveriesByPair.put(pairKey(delivery.subscriptionId(), delivery.eventId()), delivery);
    }

    @Override
    public boolean insertIfAbsent(EventDelivery delivery) {
        synchronized (monitor) {
            if (deliveriesByPair.containsKey(pairKey(delivery.subscriptionId(), delivery.eventId()))) return false;
            save(delivery);
            return true;
        }
    }

    @Override
    public Optional<EventDelivery> get(String deliveryId) {
        synchronized (monitor) {
            return Optional.ofNullable(deliveriesById.get(deliveryId));
        }
    }

    @Override
    public Optional<EventDelivery> claimNextDue(String instanceId, Instant leaseUntil, Instant now) {
        synchronized (monitor) {
            var candidate = deliveriesById.values().stream()
                    .filter(d -> d.state() == DeliveryState.PENDING && !d.availableAt().isAfter(now)
                            || d.state() == DeliveryState.SENDING && d.leaseUntil() != null && !d.leaseUntil().isAfter(now))
                    .min(Comparator.comparing(EventDelivery::createdAt).thenComparing(EventDelivery::deliveryId))
                    .orElse(null);
            if (candidate == null) return Optional.empty();
            var claimed = new EventDelivery(
                    candidate.deliveryId(), candidate.subscriptionId(), candidate.eventId(),
                    candidate.eventSubjectSeq(), DeliveryState.SENDING, candidate.attempts() + 1,
                    candidate.rootCorrelationId(), candidate.causalDepth(), candidate.availableAt(),
                    leaseUntil, instanceId, candidate.triggerKind(), candidate.triggerRef(),
                    candidate.consumedAt(), candidate.enqueuedAt(), candidate.lastError(),
                    candidate.createdAt(), candidate.dispatchedAt());
            save(claimed);
            return Optional.of(claimed);
        }
    }

    @Override
    public void markDispatched(String deliveryId, String triggerKind, String triggerRef, Instant at) {
        synchronized (monitor) {
            var d = deliveriesById.get(deliveryId);
            if (d == null) return;
            save(new EventDelivery(
                    d.deliveryId(), d.subscriptionId(), d.eventId(), d.eventSubjectSeq(),
                    DeliveryState.DISPATCHED, d.attempts(), d.rootCorrelationId(), d.causalDepth(),
                    d.availableAt(), null, null, triggerKind, triggerRef,
                    d.consumedAt(), d.enqueuedAt(), null, d.createdAt(), at));
        }
    }

    @Override
    public void markRetry(String deliveryId, Instant availableAt, String error) {
        synchronized (monitor) {
            var d = deliveriesById.get(deliveryId);
            if (d == null) return;
            save(new EventDelivery(
                    d.deliveryId(), d.subscriptionId(), d.eventId(), d.eventSubjectSeq(),
                    DeliveryState.PENDING, d.attempts(), d.rootCorrelationId(), d.causalDepth(),
                    availableAt, null, null, d.triggerKind(), d.triggerRef(),
                    d.consumedAt(), d.enqueuedAt(), error, d.createdAt(), d.dispatchedAt()));
        }
    }

    @Override
    public void markFailed(String deliveryId, String error) {
        synchronized (monitor) {
            var d = deliveriesById.get(deliveryId);
            if (d != null) save(withState(d, DeliveryState.FAILED, error));
        }
    }

    @Override
    public void markDeadLetter(String deliveryId, String error) {
        synchronized (monitor) {
            var d = deliveriesById.get(deliveryId);
            if (d != null) save(withState(d, DeliveryState.DEAD_LETTER, error));
        }
    }

    @Override
    public boolean consumeByHandler(String deliveryId, Instant at) {
        synchronized (monitor) {
            var d = deliveriesById.get(deliveryId);
            if (d == null || d.consumedAt() != null || d.state() != DeliveryState.DISPATCHED) return false;
            var sub = subscriptionsById.get(d.subscriptionId());
            if (sub != null && sub.state() == SubscriptionState.CANCELLED) return false;
            save(new EventDelivery(
                    d.deliveryId(), d.subscriptionId(), d.eventId(), d.eventSubjectSeq(),
                    d.state(), d.attempts(), d.rootCorrelationId(), d.causalDepth(),
                    d.availableAt(), d.leaseUntil(), d.ownerInstance(), d.triggerKind(), d.triggerRef(),
                    at, d.enqueuedAt(), d.lastError(), d.createdAt(), d.dispatchedAt()));
            return true;
        }
    }

    @Override
    public void markEnqueued(String deliveryId, Instant at) {
        synchronized (monitor) {
            var d = deliveriesById.get(deliveryId);
            if (d == null) return;
            save(new EventDelivery(
                    d.deliveryId(), d.subscriptionId(), d.eventId(), d.eventSubjectSeq(),
                    d.state(), d.attempts(), d.rootCorrelationId(), d.causalDepth(),
                    d.availableAt(), d.leaseUntil(), d.ownerInstance(), d.triggerKind(), d.triggerRef(),
                    d.consumedAt(), at, d.lastError(), d.createdAt(), d.dispatchedAt()));
        }
    }

    @Override
    public void releaseConsumption(String deliveryId) {
        synchronized (monitor) {
            var d = deliveriesById.get(deliveryId);
            if (d == null) return;
            save(new EventDelivery(
                    d.deliveryId(), d.subscriptionId(), d.eventId(), d.eventSubjectSeq(),
                    d.state(), d.attempts(), d.rootCorrelationId(), d.causalDepth(),
                    d.availableAt(), d.leaseUntil(), d.ownerInstance(), d.triggerKind(), d.triggerRef(),
                    null, null, d.lastError(), d.createdAt(), d.dispatchedAt()));
        }
    }

    @Override
    public List<EventDelivery> resetStaleConsumptions(Instant consumedBefore, int limit) {
        synchronized (monitor) {
            var reset = new ArrayList<EventDelivery>();
            for (var d : List.copyOf(deliveriesById.values())) {
                if (reset.size() >= limit) break;
                if (d.state() == DeliveryState.DISPATCHED && d.consumedAt() != null
                        && d.consumedAt().isBefore(consumedBefore) && d.enqueuedAt() == null) {
                    var cleared = new EventDelivery(
                            d.deliveryId(), d.subscriptionId(), d.eventId(), d.eventSubjectSeq(),
                            d.state(), d.attempts(), d.rootCorrelationId(), d.causalDepth(),
                            d.availableAt(), d.leaseUntil(), d.ownerInstance(), d.triggerKind(), d.triggerRef(),
                            null, null, d.lastError(), d.createdAt(), d.dispatchedAt());
                    save(cleared);
                    reset.add(cleared);
                }
            }
            return reset;
        }
    }

    @Override
    public long countDispatchedByCorrelation(String rootCorrelationId) {
        synchronized (monitor) {
            return deliveriesById.values().stream()
                    .filter(d -> rootCorrelationId.equals(d.rootCorrelationId()) && d.state() == DeliveryState.DISPATCHED)
                    .count();
        }
    }

    @Override
    public Optional<EventDelivery> findByTriggerRef(String triggerKind, String triggerRef) {
        synchronized (monitor) {
            return deliveriesById.values().stream()
                    .filter(d -> triggerKind.equals(d.triggerKind()) && triggerRef.equals(d.triggerRef()))
                    .findFirst();
        }
    }

    @Override
    public List<EventDelivery> listBySubscription(String subscriptionId, int limit) {
        synchronized (monitor) {
            return deliveriesById.values().stream()
                    .filter(d -> d.subscriptionId().equals(subscriptionId))
                    .sorted(Comparator.comparingLong(EventDelivery::eventSubjectSeq))
                    .limit(limit).toList();
        }
    }
}
