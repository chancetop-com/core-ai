package ai.core.server.async;

import java.util.List;

/**
 * Store for per-pod Kafka runtime convergence heartbeats.
 *
 * @author xander
 */
public interface AsyncKafkaPodStore {
    void upsertHeartbeat(AsyncKafkaPodStatus status);

    List<AsyncKafkaPodStatus> listActive(int activeWithinSeconds);

    void delete(String podInstance);
}
