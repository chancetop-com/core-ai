package ai.core.server.async.kafka;

import ai.core.server.async.AsyncKafkaControl;

/**
 * Hot-toggleable Kafka runtime channel (inbound consumer or outbound outbox dispatcher) managed by
 * {@link KafkaRuntimeSupervisor}.
 *
 * @author xander
 */
public interface KafkaRuntimeChannel {
    void start(AsyncKafkaControl control, String plainPassword);

    void drainAndStop();
}
