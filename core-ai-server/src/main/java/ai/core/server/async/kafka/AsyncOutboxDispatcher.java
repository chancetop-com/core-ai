package ai.core.server.async.kafka;

import ai.core.server.async.AsyncKafkaControl;
import ai.core.server.async.AsyncOutboxEvent;
import ai.core.server.async.AsyncOutboxStore;
import ai.core.server.messaging.PodRegistry;
import core.framework.inject.Inject;
import org.apache.kafka.common.errors.RecordTooLargeException;
import org.apache.kafka.common.errors.SerializationException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.function.BiFunction;

/**
 * Claims pending rows from {@code app.async_outbox}, delivers them via {@link KafkaOutboundSender}
 * awaiting broker ACK before marking {@code SENT}, retries transient failures with exponential
 * backoff, and isolates permanently unsendable events as {@code BLOCKED} for Admin redrive.
 *
 * @author xander
 */
public class AsyncOutboxDispatcher implements KafkaRuntimeChannel {
    public static final int MAX_PAYLOAD_BYTES = 512 * 1024;
    static final int MAX_ATTEMPTS = 12;
    private static final int CLAIM_LEASE_SECONDS = 30;
    private static final int BATCH_SIZE = 25;
    private static final long POLL_INTERVAL_MILLIS = 500;
    private static final long REAP_INTERVAL_MILLIS = 15_000;
    private static final int MAX_BACKOFF_SECONDS = 300;
    private static final Logger LOGGER = LoggerFactory.getLogger(AsyncOutboxDispatcher.class);

    static int retryDelaySeconds(int attempts) {
        int exp = Math.min(Math.max(1, attempts), 8);
        return Math.min(MAX_BACKOFF_SECONDS, 1 << exp);
    }

    private static boolean isPermanentSendError(Throwable error) {
        Throwable cursor = error;
        while (cursor instanceof ExecutionException && cursor.getCause() != null) {
            cursor = cursor.getCause();
        }
        return cursor instanceof RecordTooLargeException
                || cursor instanceof SerializationException
                || cursor instanceof IllegalArgumentException;
    }

    private final BiFunction<AsyncKafkaControl, String, KafkaOutboundSender> senderFactory;
    private final Object lifecycleLock = new Object();
    private final Semaphore wakeSignal = new Semaphore(0);
    private volatile boolean running;
    private volatile KafkaOutboundSender activeSender;
    private volatile Instant lastReapAt = Instant.EPOCH;
    private Thread dispatcherThread;

    @Inject
    AsyncOutboxStore outboxStore;
    @Inject
    PodRegistry podRegistry;

    public AsyncOutboxDispatcher() {
        this(KafkaOutboundSender::new);
    }

    AsyncOutboxDispatcher(BiFunction<AsyncKafkaControl, String, KafkaOutboundSender> senderFactory) {
        this.senderFactory = senderFactory;
    }

    @Override
    public void start(AsyncKafkaControl control, String plainPassword) {
        synchronized (lifecycleLock) {
            drainAndStop();
            activeSender = senderFactory.apply(control, plainPassword);
            running = true;
            dispatcherThread = Thread.ofVirtual().name("async-kafka-outbox-dispatcher").start(this::loop);
            LOGGER.info("async kafka outbox dispatcher started, pod={}", podId());
        }
    }

    @Override
    public void drainAndStop() {
        synchronized (lifecycleLock) {
            running = false;
            wake();
            if (dispatcherThread != null) {
                dispatcherThread.interrupt();
                try {
                    dispatcherThread.join(TimeUnit.SECONDS.toMillis(10));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                dispatcherThread = null;
            }
            if (activeSender != null) {
                try {
                    activeSender.close();
                } catch (RuntimeException e) {
                    LOGGER.warn("error closing kafka outbound sender", e);
                }
                activeSender = null;
            }
        }
    }

    public void wake() {
        if (wakeSignal.availablePermits() == 0) {
            wakeSignal.release();
        }
    }

    int dispatchBatch(KafkaOutboundSender sender) {
        maybeReapExpiredSending();
        var claimed = outboxStore.claimPending(podId(), CLAIM_LEASE_SECONDS, BATCH_SIZE);
        for (var event : claimed) {
            if (!running) break;
            deliverOne(sender, event);
        }
        return claimed.size();
    }

    void deliverOne(KafkaOutboundSender sender, AsyncOutboxEvent event) {
        if (event.destination == null || event.destination.isBlank()) {
            outboxStore.markBlocked(event.eventId, event.epoch, "KAFKA_DESTINATION_MISSING");
            return;
        }
        if (event.payloadJson != null && event.payloadJson.getBytes(StandardCharsets.UTF_8).length > MAX_PAYLOAD_BYTES) {
            outboxStore.markBlocked(event.eventId, event.epoch, "KAFKA_PAYLOAD_TOO_LARGE");
            return;
        }
        try {
            var ack = sender.send(event);
            outboxStore.markSent(event.eventId, event.epoch, ack.partition(), ack.offset(), ZonedDateTime.now());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            outboxStore.markRetry(event.eventId, event.epoch, 2, "KAFKA_SEND_INTERRUPTED");
        } catch (Exception e) {
            handleDeliveryFailure(event, e);
        }
    }

    private void handleDeliveryFailure(AsyncOutboxEvent event, Exception error) {
        var code = KafkaClientPropertiesFactory.safeErrorCode(error);
        int attempts = event.attempts != null ? event.attempts : 1;
        if (isPermanentSendError(error) || attempts >= MAX_ATTEMPTS) {
            LOGGER.warn("blocking async outbox event after failure, eventId={}, attempts={}, errorCode={}",
                    event.eventId, attempts, code);
            outboxStore.markBlocked(event.eventId, event.epoch, code);
            return;
        }
        int delaySeconds = retryDelaySeconds(attempts);
        LOGGER.warn("retrying async outbox event, eventId={}, attempts={}, delaySeconds={}, errorCode={}",
                event.eventId, attempts, delaySeconds, code);
        outboxStore.markRetry(event.eventId, event.epoch, delaySeconds, code);
    }

    private void loop() {
        while (running) {
            try {
                var sender = activeSender;
                if (sender != null && dispatchBatch(sender) > 0) {
                    continue;
                }
            } catch (Exception e) {
                LOGGER.warn("async outbox dispatch cycle failed", e);
            }
            try {
                wakeSignal.tryAcquire(POLL_INTERVAL_MILLIS, TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    private void maybeReapExpiredSending() {
        var now = Instant.now();
        if (now.toEpochMilli() - lastReapAt.toEpochMilli() < REAP_INTERVAL_MILLIS) return;
        lastReapAt = now;
        try {
            int requeued = outboxStore.requeueExpiredSending(BATCH_SIZE);
            if (requeued > 0) {
                LOGGER.info("requeued expired sending outbox events, count={}", requeued);
            }
        } catch (RuntimeException e) {
            LOGGER.warn("failed to reap expired sending outbox events", e);
        }
    }

    private String podId() {
        return podRegistry != null ? podRegistry.podId() : "local";
    }
}
