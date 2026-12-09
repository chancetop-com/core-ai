package ai.core.server.async.kafka;

import ai.core.api.server.async.AsyncKafkaHeaders;
import ai.core.server.async.AsyncKafkaControl;
import ai.core.server.async.AsyncOutboxEvent;
import ai.core.server.async.AsyncViewMapper;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.Producer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.header.Header;
import org.apache.kafka.common.header.internals.RecordHeader;
import org.apache.kafka.common.serialization.StringSerializer;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Thin Kafka producer adapter configured with {@code acks=all} and {@code enable.idempotence=true}.
 * Attaches the standard {@code x-coreai-*} headers for zero-deserialization business filtering and
 * awaits broker {@code RecordMetadata} acknowledgement before returning.
 *
 * @author xander
 */
public class KafkaOutboundSender implements AutoCloseable {
    private static final int DELIVERY_TIMEOUT_MS = 15_000;
    private static final int REQUEST_TIMEOUT_MS = 10_000;
    private static final int MAX_BLOCK_MS = 5000;
    private static final int LINGER_MS = 5;
    private static final long SEND_WAIT_SECONDS = 20;

    static Map<String, Object> producerConfigs(AsyncKafkaControl control, String plainPassword) {
        var configs = KafkaClientPropertiesFactory.fromControl(control, plainPassword);
        configs.put(ProducerConfig.ACKS_CONFIG, "all");
        configs.put(ProducerConfig.ENABLE_IDEMPOTENCE_CONFIG, Boolean.TRUE);
        configs.put(ProducerConfig.MAX_IN_FLIGHT_REQUESTS_PER_CONNECTION, 5);
        configs.put(ProducerConfig.RETRIES_CONFIG, Integer.MAX_VALUE);
        configs.put(ProducerConfig.DELIVERY_TIMEOUT_MS_CONFIG, DELIVERY_TIMEOUT_MS);
        configs.put(ProducerConfig.REQUEST_TIMEOUT_MS_CONFIG, REQUEST_TIMEOUT_MS);
        configs.put(ProducerConfig.MAX_BLOCK_MS_CONFIG, MAX_BLOCK_MS);
        configs.put(ProducerConfig.LINGER_MS_CONFIG, LINGER_MS);
        configs.put(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class.getName());
        configs.put(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, StringSerializer.class.getName());
        return configs;
    }

    static ProducerRecord<String, String> buildRecord(AsyncOutboxEvent event) {
        List<Header> headers = List.of(
                header(AsyncKafkaHeaders.SCHEMA_VERSION, Integer.toString(AsyncViewMapper.SCHEMA_VERSION)),
                header(AsyncKafkaHeaders.BUSINESS_ID, event.businessUserId),
                header(AsyncKafkaHeaders.TARGET_ID, event.targetId),
                header(AsyncKafkaHeaders.TARGET_TYPE, event.targetType),
                header(AsyncKafkaHeaders.EVENT_TYPE, event.eventType),
                header(AsyncKafkaHeaders.STATUS, event.statusLabel)
        );
        return new ProducerRecord<>(event.destination, null, event.partitionKey, event.payloadJson, headers);
    }

    private static RecordHeader header(String key, String value) {
        byte[] bytes = value != null ? value.getBytes(StandardCharsets.UTF_8) : new byte[0];
        return new RecordHeader(key, bytes);
    }

    private final Producer<String, String> producer;

    public KafkaOutboundSender(AsyncKafkaControl control, String plainPassword) {
        this(new KafkaProducer<>(producerConfigs(control, plainPassword)));
    }

    KafkaOutboundSender(Producer<String, String> producer) {
        this.producer = producer;
    }

    public DeliveryAck send(AsyncOutboxEvent event) throws ExecutionException, InterruptedException, TimeoutException {
        var record = buildRecord(event);
        var metadata = producer.send(record).get(SEND_WAIT_SECONDS, TimeUnit.SECONDS);
        return new DeliveryAck(metadata.partition(), metadata.offset());
    }

    @Override
    public void close() {
        producer.close(Duration.ofSeconds(10));
    }

    public record DeliveryAck(int partition, long offset) {
    }
}
