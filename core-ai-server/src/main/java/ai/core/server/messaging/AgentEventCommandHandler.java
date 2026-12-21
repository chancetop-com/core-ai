package ai.core.server.messaging;

import ai.core.event.EventDeliveryStore;
import ai.core.server.session.AgentSessionManager;
import ai.core.server.session.ChatMessageService;
import ai.core.server.session.SessionKnowledgeHelper;
import ai.core.utils.JsonUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Instant;
import java.util.Map;

/**
 * Handles {@link CommandType#AGENT_EVENT_TRIGGER} commands on the session owner pod with
 * durable handler-side deduplication and queue-full rollback.
 *
 * @author stephen
 */
public class AgentEventCommandHandler {
    private static final Logger LOGGER = LoggerFactory.getLogger(AgentEventCommandHandler.class);

    private final AgentSessionManager sessionManager;
    private final ChatMessageService chatMessageService;
    private final SessionOwnershipRegistry ownershipRegistry;
    private volatile EventDeliveryStore eventDeliveryStore;

    public AgentEventCommandHandler(AgentSessionManager sessionManager,
                                    ChatMessageService chatMessageService,
                                    SessionOwnershipRegistry ownershipRegistry) {
        this.sessionManager = sessionManager;
        this.chatMessageService = chatMessageService;
        this.ownershipRegistry = ownershipRegistry;
    }

    public void setEventDeliveryStore(EventDeliveryStore eventDeliveryStore) {
        this.eventDeliveryStore = eventDeliveryStore;
    }

    @SuppressWarnings("unchecked")
    public void handle(SessionCommand command) {
        var payload = JsonUtil.fromJson(Map.class, command.payload());
        var deliveryId = (String) payload.get("deliveryId");
        var prompt = (String) payload.get("prompt");
        if (deliveryId == null || prompt == null || deliveryId.isBlank() || prompt.isBlank()) {
            LOGGER.warn("invalid AGENT_EVENT_TRIGGER payload, sessionId={}", command.sessionId());
            return;
        }
        var session = sessionManager.getSession(command.sessionId(), null, command.userId());
        if (chatMessageService != null) {
            SessionKnowledgeHelper.requireSessionNotSealed(command.userId(), chatMessageService.getSessionMeta(command.sessionId()));
        }
        var store = eventDeliveryStore;
        if (store != null && !store.consumeByHandler(deliveryId, Instant.now())) {
            LOGGER.info("event trigger already consumed or subscription cancelled, skipping, deliveryId={}, sessionId={}",
                    deliveryId, command.sessionId());
            return;
        }
        boolean enqueued;
        try {
            enqueued = session.enqueueEventTrigger(prompt);
        } catch (RuntimeException | Error e) {
            if (store != null) store.releaseConsumption(deliveryId);
            throw e;
        }
        if (!enqueued) {
            if (store != null) store.releaseConsumption(deliveryId);
            throw new IllegalStateException("session command queue is full, deliveryId=" + deliveryId);
        }
        if (store != null) store.markEnqueued(deliveryId, Instant.now());
        ownershipRegistry.renew(command.sessionId());
        LOGGER.info("agent event trigger enqueued, deliveryId={}, sessionId={}", deliveryId, command.sessionId());
    }
}
