package ai.core.server.event;

import ai.core.event.EventDeliveryStore;
import ai.core.event.EventStore;
import ai.core.event.EventSubscriptionCoordinator;
import ai.core.event.EventSubscriptionStore;
import ai.core.event.SubscriberKind;
import core.framework.scheduler.Job;
import core.framework.scheduler.JobContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Instant;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Periodic scheduler job driving event subscription expiration, matching, delivery dispatch,
 * and stale session-consumption recovery.
 *
 * @author stephen
 */
public class EventDispatchJob implements Job {
    private static final Logger LOGGER = LoggerFactory.getLogger(EventDispatchJob.class);

    private final EventSubscriptionCoordinator coordinator;
    private final EventStore eventStore;
    private final EventSubscriptionStore subscriptionStore;
    private final EventDeliveryStore deliveryStore;
    private final SessionTriggerSink sessionTriggerSink;
    private final EventSubscriptionConfig config;
    private final AtomicBoolean running = new AtomicBoolean(false);

    public EventDispatchJob(EventSubscriptionCoordinator coordinator,
                            EventStore eventStore,
                            EventSubscriptionStore subscriptionStore,
                            EventDeliveryStore deliveryStore,
                            SessionTriggerSink sessionTriggerSink,
                            EventSubscriptionConfig config) {
        this.coordinator = coordinator;
        this.eventStore = eventStore;
        this.subscriptionStore = subscriptionStore;
        this.deliveryStore = deliveryStore;
        this.sessionTriggerSink = sessionTriggerSink;
        this.config = config;
    }

    @Override
    public void execute(JobContext context) {
        runTick();
    }

    public void runTick() {
        if (!config.subscriptionEnabled || !config.dispatchEnabled) return;
        if (!running.compareAndSet(false, true)) return;
        try {
            var now = Instant.now();
            var limits = new EventSubscriptionCoordinator.RunLimits(
                    config.matchBatch, config.matchBatch, config.dispatchBatch);
            var summary = coordinator.runOnce(limits, now);
            recoverStaleConsumptions(now);
            if (summary.expired() > 0 || summary.matched() > 0 || summary.dispatched() > 0
                    || summary.retried() > 0 || summary.failed() > 0 || summary.deadLettered() > 0) {
                LOGGER.info("event dispatch tick, expired={}, matched={}, dispatched={}, retried={}, failed={}, deadLettered={}",
                        summary.expired(), summary.matched(), summary.dispatched(),
                        summary.retried(), summary.failed(), summary.deadLettered());
            }
        } finally {
            running.set(false);
        }
    }

    public void wakeMatching() {
        if (!config.subscriptionEnabled || !config.dispatchEnabled) return;
        Thread.ofVirtual().name("agent-event-wake").start(this::runTick);
    }

    private void recoverStaleConsumptions(Instant now) {
        var cutoff = now.minusSeconds(config.staleConsumptionSeconds);
        var stale = deliveryStore.resetStaleConsumptions(cutoff, config.dispatchBatch);
        for (var delivery : stale) {
            if (!SessionTriggerSink.TRIGGER_KIND.equals(delivery.triggerKind())) continue;
            var sub = subscriptionStore.get(delivery.subscriptionId()).orElse(null);
            var event = eventStore.get(delivery.eventId()).orElse(null);
            if (sub == null || event == null || sub.subscriberKind() != SubscriberKind.SESSION) continue;
            try {
                sessionTriggerSink.republishForRecovery(delivery, sub, event);
            } catch (RuntimeException e) {
                LOGGER.warn("failed to republish stale event delivery, deliveryId={}", delivery.deliveryId(), e);
            }
        }
    }
}
