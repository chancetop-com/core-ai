package ai.core.server.async;

import java.util.List;

/**
 * Store for Kafka inbound record deduplication and poison-pill quarantine inspection.
 *
 * @author xander
 */
public interface AsyncInboxStore {
    boolean insertIfAbsent(AsyncInboxRecord record);

    boolean exists(String clusterId, String topicName, int partitionNo, long recordOffset);

    long countQuarantined();

    List<AsyncInboxRecord> listQuarantined(int limit);
}
