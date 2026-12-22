package ai.core.event;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Pure coordination engine implementing expire -> match -> dispatch state machine over SPI stores.
 *
 * @author stephen
 */
public class EventSubscriptionCoordinator {
    public static final int DEFAULT_MAX_ATTEMPTS = 5;
    public static final Duration DEFAULT_LEASE_DURATION = Duration.ofSeconds(30);
    public static final int DEFAULT_MATCH_BATCH = 100;
    public static final int DEFAULT_DISPATCH_BATCH = 50;
    public static final int DEFAULT_CANDIDATE_EVENTS_LIMIT = 32;
    public static final int DEFAULT_MAX_CAUSAL_DEPTH = 4;
    public static final int DEFAULT_MAX_TRIGGERS_PER_CORRELATION = 16;
    public static final List<Duration> RETRY_BACKOFF = List.of(
            Duration.ofSeconds(5),
            Duration.ofSeconds(30),
            Duration.ofMinutes(2),
            Duration.ofMinutes(10));

    private static final Logger LOGGER = LoggerFactory.getLogger(EventSubscriptionCoordinator.class);
    private static final String CORRELATION_STORM_BREAKER = "CORRELATION_STORM_BREAKER";

    public static Duration backoffForAttempt(int attempt) {
        int index = Math.max(0, Math.min(attempt - 1, RETRY_BACKOFF.size() - 1));
        return RETRY_BACKOFF.get(index);
    }

    private final EventStore eventStore;
    private final EventSubscriptionStore subscriptionStore;
    private final EventDeliveryStore deliveryStore;
    private final EventTriggerSinkRegistry sinkRegistry;
    private final EventCatalog catalog;
    private final CoordinatorConfig config;

    public EventSubscriptionCoordinator(EventStore eventStore,
                                        EventSubscriptionStore subscriptionStore,
                                        EventDeliveryStore deliveryStore,
                                        EventTriggerSinkRegistry sinkRegistry,
                                        EventCatalog catalog,
                                        String instanceId) {
        this(eventStore, subscriptionStore, deliveryStore, sinkRegistry, catalog, CoordinatorConfig.defaults(instanceId));
    }

    public EventSubscriptionCoordinator(EventStore eventStore,
                                        EventSubscriptionStore subscriptionStore,
                                        EventDeliveryStore deliveryStore,
                                        EventTriggerSinkRegistry sinkRegistry,
                                        EventCatalog catalog,
                                        CoordinatorConfig config) {
        this.eventStore = eventStore;
        this.subscriptionStore = subscriptionStore;
        this.deliveryStore = deliveryStore;
        this.sinkRegistry = sinkRegistry;
        this.catalog = catalog;
        this.config = config;
    }

    public RunSummary runOnce(RunLimits limits, Instant now) {
        int expired = subscriptionStore.expireDue(now, limits.expireLimit());
        int matched = matchActiveSubscriptions(limits.matchLimit(), now);
        var dispatchResult = dispatchDue(limits.dispatchLimit(), now);
        return new RunSummary(expired, matched, dispatchResult.dispatched(),
                dispatchResult.retried(), dispatchResult.failed(), dispatchResult.deadLettered());
    }

    public boolean matchSingleSubscription(String subscriptionId, Instant now) {
        var subOpt = subscriptionStore.get(subscriptionId);
        if (subOpt.isEmpty()) return false;
        return matchSubscription(subOpt.get(), now);
    }

    private int matchActiveSubscriptions(int limit, Instant now) {
        var active = subscriptionStore.listActiveForMatching(now, limit);
        int matched = 0;
        for (var subscription : active) {
            if (matchSubscription(subscription, now)) {
                matched++;
            }
        }
        return matched;
    }

    private boolean matchSubscription(EventSubscription subscription, Instant now) {
        if (subscription.state() != SubscriptionState.ACTIVE) return false;
        if (subscription.expiresAt() != null && !subscription.expiresAt().isAfter(now)) return false;
        if (subscription.mode() != SubscriptionMode.ONCE) return false;

        var candidates = subscriptionStore.listCandidateEvents(subscription, now, DEFAULT_CANDIDATE_EVENTS_LIMIT);
        var filter = subscription.toEventFilter();
        EventEnvelope matchedEvent = null;
        for (var event : candidates) {
            if (filter.matches(event)) {
                matchedEvent = event;
                break;
            }
        }
        if (matchedEvent == null) return false;
        var delivery = buildPendingDelivery(subscription, matchedEvent, now);
        boolean won = subscriptionStore.matchOnceAndCreateDelivery(subscription.subscriptionId(), matchedEvent, delivery, now);
        if (won) {
            LOGGER.info("matched event subscription, subscriptionId={}, eventId={}, deliveryId={}, eventType={}",
                    subscription.subscriptionId(), matchedEvent.eventId(), delivery.deliveryId(), matchedEvent.type());
        }
        return won;
    }

    private DispatchCounts dispatchDue(int limit, Instant now) {
        int dispatched = 0;
        int retried = 0;
        int failed = 0;
        int deadLettered = 0;
        for (int i = 0; i < limit; i++) {
            var claimedOpt = deliveryStore.claimNextDue(config.instanceId(), now.plus(config.leaseDuration()), now);
            if (claimedOpt.isEmpty()) break;
            var delivery = claimedOpt.get();
            var outcome = processClaimedDelivery(delivery, now);
            switch (outcome) {
                case DISPATCHED -> dispatched++;
                case RETRIED -> retried++;
                case FAILED -> failed++;
                case DEAD_LETTERED -> deadLettered++;
                default -> { }
            }
        }
        return new DispatchCounts(dispatched, retried, failed, deadLettered);
    }

    private DispatchResult processClaimedDelivery(EventDelivery delivery, Instant now) {
        var subscriptionOpt = subscriptionStore.get(delivery.subscriptionId());
        if (subscriptionOpt.isEmpty()) {
            deliveryStore.markFailed(delivery.deliveryId(), "SUBSCRIPTION_NOT_FOUND");
            return DispatchResult.FAILED;
        }
        var subscription = subscriptionOpt.get();
        if (subscription.state() == SubscriptionState.CANCELLED) {
            deliveryStore.markFailed(delivery.deliveryId(), "SUBSCRIPTION_CANCELLED");
            return DispatchResult.FAILED;
        }
        var eventOpt = eventStore.get(delivery.eventId());
        if (eventOpt.isEmpty()) {
            deliveryStore.markFailed(delivery.deliveryId(), "EVENT_NOT_FOUND");
            return DispatchResult.FAILED;
        }
        var event = eventOpt.get();

        if (isCorrelationBudgetExceeded(delivery)) {
            LOGGER.warn("correlation storm breaker tripped, deliveryId={}, subscriptionId={}, rootCorrelationId={}",
                    delivery.deliveryId(), delivery.subscriptionId(), delivery.rootCorrelationId());
            deliveryStore.markDeadLetter(delivery.deliveryId(), CORRELATION_STORM_BREAKER);
            return DispatchResult.DEAD_LETTERED;
        }

        var sinkOpt = sinkRegistry.get(subscription.subscriberKind());
        if (sinkOpt.isEmpty()) {
            deliveryStore.markFailed(delivery.deliveryId(), "SINK_NOT_REGISTERED:" + subscription.subscriberKind());
            return DispatchResult.FAILED;
        }

        var prompt = EventTriggerPrompt.render(delivery.deliveryId(), subscription, event, catalog, config.maxCausalDepth());
        var metadata = buildMetadata(delivery, subscription, event);
        var trigger = new EventTrigger(delivery.deliveryId(), subscription, event, prompt, metadata);

        TriggerOutcome outcome;
        try {
            outcome = sinkOpt.get().trigger(trigger);
        } catch (RuntimeException e) {
            outcome = TriggerOutcome.retryableFailure(errorSummary(e));
        }

        return recordOutcome(delivery, outcome, now);
    }

    private DispatchResult recordOutcome(EventDelivery delivery, TriggerOutcome outcome, Instant now) {
        if (outcome.status() == TriggerOutcome.Status.DISPATCHED) {
            deliveryStore.markDispatched(delivery.deliveryId(), outcome.triggerKind(), outcome.triggerRef(), now);
            LOGGER.info("dispatched event delivery, deliveryId={}, subscriptionId={}, triggerKind={}, triggerRef={}",
                    delivery.deliveryId(), delivery.subscriptionId(), outcome.triggerKind(), outcome.triggerRef());
            return DispatchResult.DISPATCHED;
        }
        if (outcome.status() == TriggerOutcome.Status.NON_RETRYABLE_FAILURE) {
            deliveryStore.markFailed(delivery.deliveryId(), outcome.error());
            LOGGER.warn("event delivery failed permanently, deliveryId={}, subscriptionId={}, error={}",
                    delivery.deliveryId(), delivery.subscriptionId(), outcome.error());
            return DispatchResult.FAILED;
        }
        if (delivery.attempts() >= config.maxAttempts()) {
            deliveryStore.markDeadLetter(delivery.deliveryId(), outcome.error());
            LOGGER.warn("event delivery moved to DEAD_LETTER after max attempts, deliveryId={}, subscriptionId={}, attempts={}, error={}",
                    delivery.deliveryId(), delivery.subscriptionId(), delivery.attempts(), outcome.error());
            return DispatchResult.DEAD_LETTERED;
        }
        var nextAvailable = now.plus(backoffForAttempt(delivery.attempts()));
        deliveryStore.markRetry(delivery.deliveryId(), nextAvailable, outcome.error());
        LOGGER.warn("event delivery scheduled for retry, deliveryId={}, subscriptionId={}, attempts={}, nextAvailable={}, error={}",
                delivery.deliveryId(), delivery.subscriptionId(), delivery.attempts(), nextAvailable, outcome.error());
        return DispatchResult.RETRIED;
    }

    private boolean isCorrelationBudgetExceeded(EventDelivery delivery) {
        if (config.maxTriggersPerCorrelation() <= 0) return false;
        var correlationId = delivery.rootCorrelationId();
        if (correlationId == null || correlationId.isBlank()) return false;
        return deliveryStore.countDispatchedByCorrelation(correlationId) >= config.maxTriggersPerCorrelation();
    }

    private EventDelivery buildPendingDelivery(EventSubscription subscription, EventEnvelope event, Instant now) {
        var deliveryId = "dlv_" + UUID.randomUUID();
        var correlationId = subscription.rootCorrelationId() != null
                ? subscription.rootCorrelationId()
                : event.rootCorrelationId();
        return new EventDelivery(
                deliveryId,
                subscription.subscriptionId(),
                event.eventId(),
                event.subjectSeq(),
                DeliveryState.PENDING,
                0,
                correlationId,
                subscription.causationDepth(),
                now,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                now,
                null);
    }

    private Map<String, String> buildMetadata(EventDelivery delivery, EventSubscription subscription, EventEnvelope event) {
        var meta = new LinkedHashMap<String, String>();
        meta.put("deliveryId", delivery.deliveryId());
        meta.put("subscriptionId", subscription.subscriptionId());
        meta.put("eventId", event.eventId());
        meta.put("eventType", event.type());
        meta.put("targetSubjectType", event.subjectType());
        meta.put("targetSubjectId", event.subjectId());
        meta.put("causalDepth", String.valueOf(subscription.causationDepth()));
        if (delivery.rootCorrelationId() != null) {
            meta.put("rootCorrelationId", delivery.rootCorrelationId());
        }
        var outcome = event.payload().get("outcome");
        if (outcome != null) {
            meta.put("outcome", String.valueOf(outcome));
        }
        return meta;
    }

    private String errorSummary(Throwable e) {
        var msg = e.getMessage();
        if (msg == null || msg.isBlank()) msg = e.getClass().getSimpleName();
        return msg.length() > 500 ? msg.substring(0, 500) : msg;
    }

    public record CoordinatorConfig(String instanceId, int maxAttempts, Duration leaseDuration,
                                    int maxCausalDepth, int maxTriggersPerCorrelation) {
        public static CoordinatorConfig defaults(String instanceId) {
            return new CoordinatorConfig(instanceId, DEFAULT_MAX_ATTEMPTS, DEFAULT_LEASE_DURATION,
                    DEFAULT_MAX_CAUSAL_DEPTH, DEFAULT_MAX_TRIGGERS_PER_CORRELATION);
        }
    }

    public record RunLimits(int expireLimit, int matchLimit, int dispatchLimit) {
        public static RunLimits defaults() {
            return new RunLimits(DEFAULT_MATCH_BATCH, DEFAULT_MATCH_BATCH, DEFAULT_DISPATCH_BATCH);
        }
    }

    public record RunSummary(int expired, int matched, int dispatched, int retried, int failed, int deadLettered) {
    }

    private record DispatchCounts(int dispatched, int retried, int failed, int deadLettered) {
    }

    private enum DispatchResult {
        DISPATCHED,
        RETRIED,
        FAILED,
        DEAD_LETTERED
    }
}
