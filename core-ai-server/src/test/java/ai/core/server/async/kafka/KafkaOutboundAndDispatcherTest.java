package ai.core.server.async.kafka;

import ai.core.api.server.async.AsyncKafkaHeaders;
import ai.core.server.async.AsyncOutboxEvent;
import ai.core.server.async.AsyncOutboxStore;
import ai.core.server.messaging.PodRegistry;
import org.apache.kafka.clients.producer.MockProducer;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.errors.RecordTooLargeException;
import org.apache.kafka.common.errors.TimeoutException;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutionException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Unit tests for {@link KafkaOutboundSender} and {@link AsyncOutboxDispatcher}.
 *
 * @author xander
 */
class KafkaOutboundAndDispatcherTest {
    @Test
    void senderWritesAllSixStandardHeadersAndAwaitsAck() throws Exception {
        var mockProducer = new MockProducer<>(true, null, new StringSerializer(), new StringSerializer());
        try (var sender = new KafkaOutboundSender(mockProducer)) {
            var event = sampleEvent("evt-1", 1L, 1);
            var ack = sender.send(event);

            assertEquals(0, ack.partition());
            assertEquals(0L, ack.offset());
            assertEquals(1, mockProducer.history().size());
            var record = mockProducer.history().getFirst();
            assertEquals("core-ai.dev.async.results", record.topic());
            assertEquals("order-100", record.key());
            assertEquals("1", headerValue(record, AsyncKafkaHeaders.SCHEMA_VERSION));
            assertEquals("api:biz-a", headerValue(record, AsyncKafkaHeaders.BUSINESS_ID));
            assertEquals("agent-1", headerValue(record, AsyncKafkaHeaders.TARGET_ID));
            assertEquals("AGENT", headerValue(record, AsyncKafkaHeaders.TARGET_TYPE));
            assertEquals("RUN_TERMINAL", headerValue(record, AsyncKafkaHeaders.EVENT_TYPE));
            assertEquals("SUCCEEDED", headerValue(record, AsyncKafkaHeaders.STATUS));
        }
    }

    @Test
    void dispatcherMarksSentOnAckRetriesOnTransientAndBlocksOnPermanentFailure() throws Exception {
        var outboxStore = mock(AsyncOutboxStore.class);
        var podRegistry = mock(PodRegistry.class);
        when(podRegistry.podId()).thenReturn("pod-1");
        var sender = mock(KafkaOutboundSender.class);

        var dispatcher = new AsyncOutboxDispatcher();
        dispatcher.setSenderFactory((c, p) -> sender);
        dispatcher.outboxStore = outboxStore;
        dispatcher.podRegistry = podRegistry;

        var okEvent = sampleEvent("evt-ok", 1L, 1);
        when(sender.send(okEvent)).thenReturn(new KafkaOutboundSender.DeliveryAck(2, 42L));
        dispatcher.deliverOne(sender, okEvent);
        verify(outboxStore).markSent(eq("evt-ok"), eq(1L), eq(2), eq(42L), any());

        var retryEvent = sampleEvent("evt-retry", 2L, 2);
        when(sender.send(retryEvent)).thenThrow(new ExecutionException(new TimeoutException("broker timeout")));
        dispatcher.deliverOne(sender, retryEvent);
        verify(outboxStore).markRetry(eq("evt-retry"), eq(2L), anyInt(), eq("KAFKA_TIMEOUT"));

        var blockedEvent = sampleEvent("evt-big", 3L, 1);
        when(sender.send(blockedEvent)).thenThrow(new ExecutionException(new RecordTooLargeException("too big")));
        dispatcher.deliverOne(sender, blockedEvent);
        verify(outboxStore).markBlocked("evt-big", 3L, "KAFKA_BROKER_UNREACHABLE");
    }

    private AsyncOutboxEvent sampleEvent(String eventId, long epoch, int attempts) {
        var event = new AsyncOutboxEvent();
        event.eventId = eventId;
        event.invocationId = "inv-1";
        event.businessUserId = "api:biz-a";
        event.targetType = "AGENT";
        event.targetId = "agent-1";
        event.destination = "core-ai.dev.async.results";
        event.partitionKey = "order-100";
        event.eventType = "RUN_TERMINAL";
        event.statusLabel = "SUCCEEDED";
        event.payloadJson = "{\"event_id\":\"" + eventId + "\"}";
        event.epoch = epoch;
        event.attempts = attempts;
        return event;
    }

    private String headerValue(ProducerRecord<String, String> record, String key) {
        var header = record.headers().lastHeader(key);
        return header != null ? new String(header.value(), StandardCharsets.UTF_8) : null;
    }
}
