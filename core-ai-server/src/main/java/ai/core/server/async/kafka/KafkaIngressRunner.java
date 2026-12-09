package ai.core.server.async.kafka;

import ai.core.server.async.AsyncKafkaControl;
import core.framework.inject.Inject;
import org.apache.kafka.clients.consumer.CloseOptions;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecords;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.consumer.NoOffsetForPartitionException;
import org.apache.kafka.clients.consumer.OffsetAndMetadata;
import org.apache.kafka.clients.consumer.OffsetOutOfRangeException;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.errors.WakeupException;
import org.apache.kafka.common.serialization.ByteArrayDeserializer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.function.BiFunction;

/**
 * Native {@code KafkaConsumer<byte[], byte[]>} runner with manual contiguous per-partition offset
 * commits after PostgreSQL commit, {@code auto.offset.reset=none} (auto-initializing only brand-new
 * empty partitions at offset 0 while keeping non-empty partitions fail-closed), and partition
 * pause/resume backoff during transient database outages.
 *
 * @author xander
 */
public class KafkaIngressRunner implements KafkaRuntimeChannel {
    private static final int MAX_POLL_RECORDS = 20;
    private static final int MAX_POLL_INTERVAL_MS = 300_000;
    private static final Duration POLL_TIMEOUT = Duration.ofMillis(250);
    private static final long MIN_PAUSE_SECONDS = 2;
    private static final long MAX_PAUSE_SECONDS = 30;
    private static final Logger LOGGER = LoggerFactory.getLogger(KafkaIngressRunner.class);

    static Map<String, Object> consumerConfigs(AsyncKafkaControl control, String plainPassword) {
        var configs = KafkaClientPropertiesFactory.fromControl(control, plainPassword);
        configs.put(ConsumerConfig.GROUP_ID_CONFIG, control.consumerGroupId != null
                ? control.consumerGroupId
                : AsyncKafkaControl.DEFAULT_CONSUMER_GROUP_ID);
        configs.put(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, Boolean.FALSE);
        configs.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "none");
        configs.put(ConsumerConfig.MAX_POLL_RECORDS_CONFIG, MAX_POLL_RECORDS);
        configs.put(ConsumerConfig.MAX_POLL_INTERVAL_MS_CONFIG, MAX_POLL_INTERVAL_MS);
        configs.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, ByteArrayDeserializer.class.getName());
        configs.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, ByteArrayDeserializer.class.getName());
        return configs;
    }

    private BiFunction<AsyncKafkaControl, String, Consumer<byte[], byte[]>> consumerFactory =
            (control, password) -> new KafkaConsumer<>(consumerConfigs(control, password));
    private final Object lifecycleLock = new Object();
    private final Set<TopicPartition> invalidOffsetPartitions = ConcurrentHashMap.newKeySet();
    private volatile boolean running;
    private volatile Consumer<byte[], byte[]> activeConsumer;
    private Thread consumerThread;

    @Inject
    KafkaIngressProcessor processor;

    void setConsumerFactory(BiFunction<AsyncKafkaControl, String, Consumer<byte[], byte[]>> consumerFactory) {
        this.consumerFactory = consumerFactory;
    }

    @Override
    public void start(AsyncKafkaControl control, String plainPassword) {
        synchronized (lifecycleLock) {
            drainAndStop();
            var topic = control.requestTopic;
            if (topic == null || topic.isBlank()) {
                throw new IllegalArgumentException("request_topic is required to start Kafka ingress");
            }
            var consumer = consumerFactory.apply(control, plainPassword);
            invalidOffsetPartitions.clear();
            activeConsumer = consumer;
            running = true;
            consumerThread = Thread.ofVirtual().name("async-kafka-ingress").start(() -> runLoop(consumer, control));
            LOGGER.info("async kafka ingress runner started, topic={}, group={}", topic, control.consumerGroupId);
        }
    }

    @Override
    public void drainAndStop() {
        synchronized (lifecycleLock) {
            running = false;
            var consumer = activeConsumer;
            if (consumer != null) {
                consumer.wakeup();
            }
            if (consumerThread != null) {
                try {
                    consumerThread.join(TimeUnit.SECONDS.toMillis(15));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                consumerThread = null;
            }
            activeConsumer = null;
            invalidOffsetPartitions.clear();
        }
    }

    boolean processBatch(Consumer<byte[], byte[]> consumer, ConsumerRecords<byte[], byte[]> records,
                         AsyncKafkaControl control) {
        if (records.isEmpty()) return true;
        var clusterId = control.clusterId != null && !control.clusterId.isBlank() ? control.clusterId : "default";
        var offsetsToCommit = new HashMap<TopicPartition, OffsetAndMetadata>();
        boolean healthy = true;

        for (var partition : records.partitions()) {
            var partitionRecords = records.records(partition);
            long contiguousNextOffset = -1;
            for (var record : partitionRecords) {
                if (!running) break;
                try {
                    var incoming = new KafkaIngressProcessor.IncomingRecord(
                            clusterId, record.topic(), record.partition(), record.offset(), record.value());
                    processor.process(incoming, control);
                    contiguousNextOffset = record.offset() + 1;
                } catch (RuntimeException e) {
                    healthy = false;
                    LOGGER.error("transient error persisting kafka record, rewinding partition without commit, topic={}, partition={}, offset={}",
                            record.topic(), record.partition(), record.offset(), e);
                    consumer.seek(partition, record.offset());
                    break;
                }
            }
            if (contiguousNextOffset >= 0) {
                offsetsToCommit.put(partition, new OffsetAndMetadata(contiguousNextOffset));
            }
        }

        if (!offsetsToCommit.isEmpty()) {
            consumer.commitSync(offsetsToCommit);
        }
        return healthy;
    }

    ConsumerRecords<byte[], byte[]> pollSafely(Consumer<byte[], byte[]> consumer) {
        try {
            return consumer.poll(POLL_TIMEOUT);
        } catch (NoOffsetForPartitionException e) {
            handleNoCommittedOffset(consumer, e.partitions());
            return null;
        } catch (OffsetOutOfRangeException e) {
            pauseInvalidOffsetPartitions(consumer, e.partitions(), "OFFSET_OUT_OF_RANGE");
            return null;
        }
    }

    @SuppressWarnings("PMD.UseTryWithResources")
    private void runLoop(Consumer<byte[], byte[]> consumer, AsyncKafkaControl control) {
        var pausedUntil = Instant.EPOCH;
        long pauseBackoffSeconds = MIN_PAUSE_SECONDS;
        try {
            consumer.subscribe(List.of(control.requestTopic));
            while (running) {
                pausedUntil = maybeResume(consumer, pausedUntil);
                var records = pollSafely(consumer);
                if (records == null) continue;
                if (records.isEmpty()) continue;

                boolean batchHealthy = processBatch(consumer, records, control);
                if (batchHealthy) {
                    pauseBackoffSeconds = MIN_PAUSE_SECONDS;
                } else {
                    pausedUntil = pauseAssigned(consumer, pauseBackoffSeconds);
                    pauseBackoffSeconds = Math.min(MAX_PAUSE_SECONDS, pauseBackoffSeconds * 2);
                }
            }
        } catch (WakeupException e) {
            if (running) {
                LOGGER.warn("unexpected wakeup in kafka ingress runner", e);
            }
        } catch (Exception e) {
            LOGGER.error("kafka ingress runner terminated unexpectedly", e);
        } finally {
            closeQuietly(consumer);
            LOGGER.info("async kafka ingress runner stopped");
        }
    }

    private void closeQuietly(Consumer<byte[], byte[]> consumer) {
        try {
            consumer.close(CloseOptions.timeout(Duration.ofSeconds(10)));
        } catch (RuntimeException e) {
            LOGGER.warn("error closing kafka ingress consumer", e);
        }
    }

    private void handleNoCommittedOffset(Consumer<byte[], byte[]> consumer, Set<TopicPartition> partitions) {
        if (partitions == null || partitions.isEmpty()) return;
        Map<TopicPartition, Long> beginning;
        Map<TopicPartition, Long> end;
        try {
            beginning = consumer.beginningOffsets(partitions);
            end = consumer.endOffsets(partitions);
        } catch (RuntimeException e) {
            LOGGER.warn("failed to inspect partition offsets while handling missing committed offset, will retry, partitions={}",
                    partitions, e);
            return;
        }

        var initialOffsets = new HashMap<TopicPartition, OffsetAndMetadata>();
        var nonEmptyPartitions = new HashSet<TopicPartition>();
        for (var partition : partitions) {
            if (Long.valueOf(0L).equals(beginning.get(partition)) && Long.valueOf(0L).equals(end.get(partition))) {
                consumer.seek(partition, 0L);
                initialOffsets.put(partition, new OffsetAndMetadata(0L));
            } else {
                nonEmptyPartitions.add(partition);
            }
        }
        if (!initialOffsets.isEmpty()) {
            consumer.commitSync(initialOffsets);
            LOGGER.info("initialized committed offset=0 for empty kafka partitions on first startup, partitions={}",
                    initialOffsets.keySet());
        }
        if (!nonEmptyPartitions.isEmpty()) {
            pauseInvalidOffsetPartitions(consumer, nonEmptyPartitions, "NO_COMMITTED_OFFSET");
        }
    }

    private void pauseInvalidOffsetPartitions(Consumer<byte[], byte[]> consumer, Set<TopicPartition> partitions, String reason) {
        if (partitions != null && !partitions.isEmpty()) {
            invalidOffsetPartitions.addAll(partitions);
            consumer.pause(partitions);
            try {
                consumer.seekToEnd(partitions);
            } catch (RuntimeException e) {
                LOGGER.warn("failed to park paused kafka partitions at end position, partitions={}", partitions, e);
            }
        }
        LOGGER.error("paused kafka partitions due to {}, manual operator offset reset required, partitions={}",
                reason, partitions);
    }

    private Instant pauseAssigned(Consumer<byte[], byte[]> consumer, long delaySeconds) {
        var assigned = consumer.assignment();
        if (!assigned.isEmpty()) {
            consumer.pause(assigned);
            LOGGER.warn("paused kafka ingress partitions for {}s due to database error, partitions={}",
                    delaySeconds, assigned.size());
        }
        return Instant.now().plusSeconds(delaySeconds);
    }

    private Instant maybeResume(Consumer<byte[], byte[]> consumer, Instant pausedUntil) {
        if (pausedUntil.equals(Instant.EPOCH) || Instant.now().isBefore(pausedUntil)) {
            return pausedUntil;
        }
        var resumable = new HashSet<>(consumer.paused());
        resumable.removeAll(invalidOffsetPartitions);
        if (!resumable.isEmpty()) {
            consumer.resume(resumable);
            LOGGER.info("resumed kafka ingress partitions after backoff, partitions={}", resumable.size());
        }
        return Instant.EPOCH;
    }
}
