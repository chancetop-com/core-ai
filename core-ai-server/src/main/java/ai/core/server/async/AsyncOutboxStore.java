package ai.core.server.async;

import java.time.ZonedDateTime;
import java.util.List;
import java.util.Optional;

/**
 * Durable transactional outbox store for asynchronous Kafka result events.
 *
 * @author xander
 */
public interface AsyncOutboxStore {
    String STATE_PENDING = "PENDING";
    String STATE_SENDING = "SENDING";
    String STATE_SENT = "SENT";
    String STATE_BLOCKED = "BLOCKED";

    boolean insertIfAbsent(AsyncOutboxEvent event);

    Optional<String> findLatestStateByInvocationId(String invocationId);

    long countByState(String state);

    Optional<Long> oldestPendingAgeSeconds();

    List<AsyncOutboxEvent> listBlocked(int limit);

    int redriveByEventIds(List<String> eventIds);

    int redriveBlockedBatch(int limit);

    List<AsyncOutboxEvent> claimPending(String ownerInstance, int leaseSeconds, int limit);

    boolean markSent(String eventId, long epoch, int brokerPartition, long brokerOffset, ZonedDateTime sentAt);

    boolean markRetry(String eventId, long epoch, int delaySeconds, String safeErrorCode);

    boolean markBlocked(String eventId, long epoch, String safeErrorCode);

    int requeueExpiredSending(int limit);
}
