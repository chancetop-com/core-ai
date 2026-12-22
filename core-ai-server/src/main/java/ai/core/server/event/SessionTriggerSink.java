package ai.core.server.event;

import ai.core.event.EventCatalog;
import ai.core.event.EventDelivery;
import ai.core.event.EventEnvelope;
import ai.core.event.EventSubscription;
import ai.core.event.EventTrigger;
import ai.core.event.EventTriggerPrompt;
import ai.core.event.EventTriggerSink;
import ai.core.event.TriggerOutcome;
import ai.core.server.messaging.PgCommandQueue;
import ai.core.server.messaging.SessionCommand;
import ai.core.server.messaging.SessionOwnershipRegistry;
import ai.core.server.session.SessionRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * {@link EventTriggerSink} delivering triggers to a chat session via {@link PgCommandQueue} without
 * blocking the dispatcher on local session rebuild.
 *
 * @author stephen
 */
public class SessionTriggerSink implements EventTriggerSink {
    public static final String TRIGGER_KIND = "SESSION_COMMAND";
    private static final Logger LOGGER = LoggerFactory.getLogger(SessionTriggerSink.class);

    private final SessionRegistry sessionRegistry;
    private final SessionOwnershipRegistry ownershipRegistry;
    private final PgCommandQueue pgCommandQueue;
    private final EventCatalog catalog;
    private final EventSubscriptionConfig config;

    public SessionTriggerSink(SessionRegistry sessionRegistry,
                              SessionOwnershipRegistry ownershipRegistry,
                              PgCommandQueue pgCommandQueue,
                              EventCatalog catalog,
                              EventSubscriptionConfig config) {
        this.sessionRegistry = sessionRegistry;
        this.ownershipRegistry = ownershipRegistry;
        this.pgCommandQueue = pgCommandQueue;
        this.catalog = catalog;
        this.config = config;
    }

    @Override
    public TriggerOutcome trigger(EventTrigger trigger) {
        var sub = trigger.subscription();
        var sessionId = sub.subscriberId();
        var session = sessionRegistry.get(sessionId);
        if (session == null || session.deletedAt != null) {
            return TriggerOutcome.nonRetryableFailure("SUBSCRIBER_UNAVAILABLE: session not found");
        }
        if (!sub.ownerUserId().equals(session.userId)) {
            return TriggerOutcome.nonRetryableFailure("OWNER_MISMATCH: session belongs to another user");
        }
        var payload = buildCommandPayload(trigger.deliveryId(), sub, trigger.event(), trigger.renderedPrompt());
        var command = SessionCommand.agentEventTrigger(sessionId, sub.ownerUserId(), trigger.deliveryId(), payload);
        var owner = ownershipRegistry.getOwner(sessionId);
        pgCommandQueue.publish(command, owner);
        LOGGER.info("published AGENT_EVENT_TRIGGER command, deliveryId={}, sessionId={}, targetPod={}",
                trigger.deliveryId(), sessionId, owner);
        return TriggerOutcome.dispatched(TRIGGER_KIND, trigger.deliveryId());
    }

    public void republishForRecovery(EventDelivery delivery, EventSubscription subscription, EventEnvelope event) {
        var prompt = EventTriggerPrompt.render(delivery.deliveryId(), subscription, event, catalog,
                config.effectiveMaxCausalDepth());
        var payload = buildCommandPayload(delivery.deliveryId(), subscription, event, prompt);
        var command = SessionCommand.agentEventTrigger(
                subscription.subscriberId(), subscription.ownerUserId(), delivery.deliveryId(), payload);
        var owner = ownershipRegistry.getOwner(subscription.subscriberId());
        pgCommandQueue.publish(command, owner);
        LOGGER.warn("republished stale AGENT_EVENT_TRIGGER command, deliveryId={}, sessionId={}, targetPod={}",
                delivery.deliveryId(), subscription.subscriberId(), owner);
    }

    private Map<String, Object> buildCommandPayload(String deliveryId, EventSubscription subscription,
                                                    EventEnvelope event, String prompt) {
        var map = new LinkedHashMap<String, Object>();
        map.put("deliveryId", deliveryId);
        map.put("subscriptionId", subscription.subscriptionId());
        map.put("eventId", event.eventId());
        map.put("eventType", event.type());
        map.put("targetSubjectType", event.subjectType());
        map.put("targetSubjectId", event.subjectId());
        var outcome = event.payload().get("outcome");
        if (outcome != null) map.put("outcome", String.valueOf(outcome));
        map.put("causalDepth", subscription.causationDepth());
        if (subscription.rootCorrelationId() != null) {
            map.put("rootCorrelationId", subscription.rootCorrelationId());
        }
        map.put("prompt", prompt);
        return map;
    }
}
