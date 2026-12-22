package ai.core.event;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Thread-safe in-memory reference runtime implementing {@link EventStore},
 * {@link EventSubscriptionStore}, and {@link EventDeliveryStore} for core tests.
 *
 * @author stephen
 */
public class InMemoryEventSubscriptionRuntime {
    private static String subjectKey(String subjectType, String subjectId) {
        return subjectType + ":" + subjectId;
    }

    private static String dedupeMapKey(String subjectType, String subjectId, String dedupeKey) {
        return subjectType + ":" + subjectId + ":" + dedupeKey;
    }

    private static String idempotencyMapKey(String ownerUserId, String idempotencyKey) {
        return ownerUserId + ":" + idempotencyKey;
    }

    private static EventSubscription copySubWithState(EventSubscription sub, SubscriptionState state,
                                                      String matchedEventId, long lastMatchedSeq, Instant at) {
        return new EventSubscription(
                sub.subscriptionId(), sub.subscriberKind(), sub.subscriberId(), sub.ownerUserId(),
                sub.targetSubjectType(), sub.targetSubjectId(), sub.eventTypes(), sub.filter(),
                sub.mode(), sub.instruction(), sub.originalTask(), sub.notifyOnExpiry(),
                state, sub.causationDepth(), sub.rootCorrelationId(),
                sub.afterSeq(), lastMatchedSeq, sub.idempotencyKey(), sub.createdByRunId(),
                matchedEventId, state == SubscriptionState.MATCHED ? at : sub.matchedAt(),
                sub.createdAt(), sub.expiresAt(), at);
    }

    private final Object monitor = new Object();
    private final Map<String, EventEnvelope> eventsById = new LinkedHashMap<>();
    private final Map<String, List<EventEnvelope>> eventsBySubject = new LinkedHashMap<>();
    private final Map<String, EventEnvelope> eventsByDedupe = new LinkedHashMap<>();
    private final Map<String, EventSubscription> subscriptionsById = new LinkedHashMap<>();
    private final Map<String, EventSubscription> subscriptionsByIdempotency = new LinkedHashMap<>();

    private final EventStore eventStore;
    private final EventSubscriptionStore subscriptionStore;
    private final InMemoryEventDeliveryStore deliveryStore;
    private final EventCatalog catalog;
    private final EventTriggerSinkRegistry sinkRegistry;
    private final EventSubscriptionCoordinator coordinator;

    public InMemoryEventSubscriptionRuntime() {
        this(EventCatalog.defaultCatalog(), new EventTriggerSinkRegistry(),
                EventSubscriptionCoordinator.CoordinatorConfig.defaults("in-memory"));
    }

    public InMemoryEventSubscriptionRuntime(EventCatalog catalog,
                                            EventTriggerSinkRegistry sinkRegistry,
                                            EventSubscriptionCoordinator.CoordinatorConfig config) {
        this.catalog = catalog;
        this.sinkRegistry = sinkRegistry;
        this.eventStore = new InMemoryEventStore();
        this.deliveryStore = new InMemoryEventDeliveryStore(monitor, subscriptionsById);
        this.subscriptionStore = new InMemorySubscriptionStore();
        this.coordinator = new EventSubscriptionCoordinator(
                eventStore, subscriptionStore, deliveryStore, sinkRegistry, catalog, config);
    }

    public EventStore eventStore() {
        return eventStore;
    }

    public EventSubscriptionStore subscriptionStore() {
        return subscriptionStore;
    }

    public EventDeliveryStore deliveryStore() {
        return deliveryStore;
    }

    public EventCatalog catalog() {
        return catalog;
    }

    public EventTriggerSinkRegistry sinkRegistry() {
        return sinkRegistry;
    }

    public EventSubscriptionCoordinator coordinator() {
        return coordinator;
    }

    int eventCount() {
        synchronized (monitor) {
            return eventsById.size() + eventsBySubject.size() + eventsByDedupe.size();
        }
    }

    int subscriptionCount() {
        synchronized (monitor) {
            return subscriptionsById.size() + subscriptionsByIdempotency.size();
        }
    }

    private void saveSubscription(EventSubscription updated) {
        subscriptionsById.put(updated.subscriptionId(), updated);
        if (updated.idempotencyKey() != null) {
            subscriptionsByIdempotency.put(idempotencyMapKey(updated.ownerUserId(), updated.idempotencyKey()), updated);
        }
    }

    private final class InMemoryEventStore implements EventStore {
        @Override
        public EventEnvelope append(NewEvent event) {
            synchronized (monitor) {
                if (event.dedupeKey() != null) {
                    var existing = eventsByDedupe.get(dedupeMapKey(event.subjectType(), event.subjectId(), event.dedupeKey()));
                    if (existing != null) return existing;
                }
                var list = eventsBySubject.computeIfAbsent(subjectKey(event.subjectType(), event.subjectId()), k -> new ArrayList<>());
                var envelope = new EventEnvelope(
                        "evt_" + UUID.randomUUID(), event.type(), event.subjectType(), event.subjectId(),
                        list.size() + 1L, event.dedupeKey(), event.schemaVersion(),
                        event.occurredAt() != null ? event.occurredAt() : Instant.now(),
                        event.payload(), event.attributes(), event.causalDepth(), event.rootCorrelationId());
                list.add(envelope);
                eventsById.put(envelope.eventId(), envelope);
                if (envelope.dedupeKey() != null) {
                    eventsByDedupe.put(dedupeMapKey(envelope.subjectType(), envelope.subjectId(), envelope.dedupeKey()), envelope);
                }
                return envelope;
            }
        }

        @Override
        public Optional<EventEnvelope> get(String eventId) {
            synchronized (monitor) {
                return Optional.ofNullable(eventsById.get(eventId));
            }
        }

        @Override
        public List<EventEnvelope> list(String subjectType, String subjectId, long afterSeq, int limit) {
            synchronized (monitor) {
                return eventsBySubject.getOrDefault(subjectKey(subjectType, subjectId), List.of()).stream()
                        .filter(e -> e.subjectSeq() > afterSeq).limit(limit).toList();
            }
        }

        @Override
        public long lastSeq(String subjectType, String subjectId) {
            synchronized (monitor) {
                var list = eventsBySubject.getOrDefault(subjectKey(subjectType, subjectId), List.of());
                return list.isEmpty() ? 0L : list.getLast().subjectSeq();
            }
        }
    }

    private final class InMemorySubscriptionStore implements EventSubscriptionStore {
        @Override
        public EventSubscription insertIfAbsent(EventSubscription subscription) {
            synchronized (monitor) {
                if (subscription.idempotencyKey() != null) {
                    var existing = subscriptionsByIdempotency.get(idempotencyMapKey(subscription.ownerUserId(), subscription.idempotencyKey()));
                    if (existing != null) return existing;
                }
                saveSubscription(subscription);
                return subscription;
            }
        }

        @Override
        public Optional<EventSubscription> get(String subscriptionId) {
            synchronized (monitor) {
                return Optional.ofNullable(subscriptionsById.get(subscriptionId));
            }
        }

        @Override
        public List<EventSubscription> listActiveForMatching(Instant now, int limit) {
            synchronized (monitor) {
                return subscriptionsById.values().stream()
                        .filter(s -> s.state() == SubscriptionState.ACTIVE
                                && (s.expiresAt() == null || s.expiresAt().isAfter(now)))
                        .sorted(Comparator.comparing(EventSubscription::createdAt))
                        .limit(limit).toList();
            }
        }

        @Override
        public List<EventEnvelope> listCandidateEvents(EventSubscription subscription, Instant now, int limit) {
            synchronized (monitor) {
                var current = subscriptionsById.get(subscription.subscriptionId());
                if (current == null || current.state() != SubscriptionState.ACTIVE) return List.of();
                if (current.expiresAt() != null && !current.expiresAt().isAfter(now)) return List.of();
                long floor = Math.max(current.afterSeq(), current.lastMatchedSeq());
                var list = eventsBySubject.getOrDefault(subjectKey(current.targetSubjectType(), current.targetSubjectId()), List.of());
                var candidates = new ArrayList<EventEnvelope>();
                for (var event : list) {
                    if (event.subjectSeq() <= floor || deliveryStore.containsPair(current.subscriptionId(), event.eventId())) {
                        continue;
                    }
                    candidates.add(event);
                    if (candidates.size() >= limit) break;
                }
                return candidates;
            }
        }

        @Override
        public boolean matchOnceAndCreateDelivery(String subscriptionId, EventEnvelope event, EventDelivery delivery, Instant matchedAt) {
            synchronized (monitor) {
                var sub = subscriptionsById.get(subscriptionId);
                if (sub == null || sub.state() != SubscriptionState.ACTIVE) return false;
                if (sub.expiresAt() != null && !sub.expiresAt().isAfter(matchedAt)) return false;
                if (deliveryStore.containsPair(subscriptionId, event.eventId())) return false;
                saveSubscription(copySubWithState(sub, SubscriptionState.MATCHED, event.eventId(), event.subjectSeq(), matchedAt));
                deliveryStore.save(delivery);
                return true;
            }
        }

        @Override
        public boolean cancel(String subscriptionId, String ownerUserId, Instant at) {
            synchronized (monitor) {
                var sub = subscriptionsById.get(subscriptionId);
                if (sub == null || !sub.ownerUserId().equals(ownerUserId)) return false;
                boolean canCancel = sub.state() == SubscriptionState.ACTIVE
                        || sub.state() == SubscriptionState.MATCHED && deliveryStore.hasUnconsumed(subscriptionId);
                if (!canCancel) return false;
                saveSubscription(copySubWithState(sub, SubscriptionState.CANCELLED, sub.matchedEventId(), sub.lastMatchedSeq(), at));
                deliveryStore.cancelUnconsumed(subscriptionId);
                return true;
            }
        }

        @Override
        public int expireDue(Instant now, int limit) {
            synchronized (monitor) {
                int count = 0;
                for (var sub : List.copyOf(subscriptionsById.values())) {
                    if (count >= limit) break;
                    if (sub.state() == SubscriptionState.ACTIVE && sub.expiresAt() != null && !sub.expiresAt().isAfter(now)) {
                        saveSubscription(copySubWithState(sub, SubscriptionState.EXPIRED, sub.matchedEventId(), sub.lastMatchedSeq(), now));
                        count++;
                    }
                }
                return count;
            }
        }

        @Override
        public List<EventSubscription> list(SubscriberKind subscriberKind, String subscriberId, int limit) {
            synchronized (monitor) {
                return subscriptionsById.values().stream()
                        .filter(s -> s.subscriberKind() == subscriberKind && s.subscriberId().equals(subscriberId))
                        .sorted(Comparator.comparing(EventSubscription::createdAt).reversed())
                        .limit(limit).toList();
            }
        }

        @Override
        public List<EventSubscription> listActiveByOwner(String ownerUserId, int limit) {
            synchronized (monitor) {
                return subscriptionsById.values().stream()
                        .filter(s -> s.ownerUserId().equals(ownerUserId) && s.state() == SubscriptionState.ACTIVE)
                        .limit(limit).toList();
            }
        }

        @Override
        public long countActiveByOwner(String ownerUserId) {
            synchronized (monitor) {
                return subscriptionsById.values().stream()
                        .filter(s -> s.ownerUserId().equals(ownerUserId) && s.state() == SubscriptionState.ACTIVE)
                        .count();
            }
        }

        @Override
        public long countActiveByTarget(String targetSubjectType, String targetSubjectId) {
            synchronized (monitor) {
                return subscriptionsById.values().stream()
                        .filter(s -> s.state() == SubscriptionState.ACTIVE
                                && s.targetSubjectType().equals(targetSubjectType)
                                && s.targetSubjectId().equals(targetSubjectId))
                        .count();
            }
        }
    }
}
