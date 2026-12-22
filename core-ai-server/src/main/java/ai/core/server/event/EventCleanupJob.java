package ai.core.server.event;

import core.framework.scheduler.Job;
import core.framework.scheduler.JobContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Duration;
import java.time.Instant;

/**
 * Retention cleanup job deleting expired terminal deliveries, subscriptions, and old events
 * in foreign-key-safe order.
 *
 * @author stephen
 */
public class EventCleanupJob implements Job {
    private static final Logger LOGGER = LoggerFactory.getLogger(EventCleanupJob.class);
    private static final int BATCH_LIMIT = 1000;

    private final PgEventDeliveryStore deliveryStore;
    private final PgEventSubscriptionStore subscriptionStore;
    private final PgEventStore eventStore;
    private final EventSubscriptionConfig config;

    public EventCleanupJob(PgEventDeliveryStore deliveryStore,
                           PgEventSubscriptionStore subscriptionStore,
                           PgEventStore eventStore,
                           EventSubscriptionConfig config) {
        this.deliveryStore = deliveryStore;
        this.subscriptionStore = subscriptionStore;
        this.eventStore = eventStore;
        this.config = config;
    }

    @Override
    public void execute(JobContext context) {
        cleanup(Instant.now());
    }

    public CleanupResult cleanup(Instant now) {
        var terminalCutoff = now.minus(Duration.ofDays(config.terminalRetentionDays));
        var deadLetterCutoff = now.minus(Duration.ofDays(config.deadLetterRetentionDays));
        var eventCutoff = now.minus(Duration.ofDays(config.eventRetentionDays));

        int deliveries = deliveryStore.deleteTerminalBefore(terminalCutoff, deadLetterCutoff, BATCH_LIMIT);
        int subscriptions = subscriptionStore.deleteTerminalUpdatedBefore(terminalCutoff, BATCH_LIMIT);
        int events = eventStore.deleteRecordedBefore(eventCutoff, BATCH_LIMIT);

        if (deliveries > 0 || subscriptions > 0 || events > 0) {
            LOGGER.info("event cleanup finished, deliveries={}, subscriptions={}, events={}",
                    deliveries, subscriptions, events);
        }
        return new CleanupResult(deliveries, subscriptions, events);
    }

    public record CleanupResult(int deliveries, int subscriptions, int events) {
    }
}
