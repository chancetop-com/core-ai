package ai.core.event;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * SPI for durable delivery outbox storage with leasing, retries, and handler deduplication.
 *
 * @author stephen
 */
public interface EventDeliveryStore {
    boolean insertIfAbsent(EventDelivery delivery);

    Optional<EventDelivery> get(String deliveryId);

    Optional<EventDelivery> claimNextDue(String instanceId, Instant leaseUntil, Instant now);

    void markDispatched(String deliveryId, String triggerKind, String triggerRef, Instant at);

    void markRetry(String deliveryId, Instant availableAt, String error);

    void markFailed(String deliveryId, String error);

    void markDeadLetter(String deliveryId, String error);

    boolean consumeByHandler(String deliveryId, Instant at);

    void markEnqueued(String deliveryId, Instant at);

    void releaseConsumption(String deliveryId);

    List<EventDelivery> resetStaleConsumptions(Instant consumedBefore, int limit);

    long countDispatchedByCorrelation(String rootCorrelationId);

    Optional<EventDelivery> findByTriggerRef(String triggerKind, String triggerRef);

    List<EventDelivery> listBySubscription(String subscriptionId, int limit);
}
