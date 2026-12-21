package ai.core.event;

import java.time.Instant;

/**
 * Durable delivery outbox record for one matched (subscription, event) pair.
 *
 * @author stephen
 */
public record EventDelivery(
        String deliveryId,
        String subscriptionId,
        String eventId,
        long eventSubjectSeq,
        DeliveryState state,
        int attempts,
        String rootCorrelationId,
        int causalDepth,
        Instant availableAt,
        Instant leaseUntil,
        String ownerInstance,
        String triggerKind,
        String triggerRef,
        Instant consumedAt,
        Instant enqueuedAt,
        String lastError,
        Instant createdAt,
        Instant dispatchedAt) {
}
