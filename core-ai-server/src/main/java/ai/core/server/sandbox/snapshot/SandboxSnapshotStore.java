package ai.core.server.sandbox.snapshot;

import java.time.ZonedDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * @author stephen
 */
public interface SandboxSnapshotStore {
    void insert(SandboxSnapshotDoc doc);

    SandboxSnapshotDoc findLatestAvailable(String sessionId);

    default Map<String, SandboxSnapshotDoc> findLatestAvailableBySessions(List<String> sessionIds) {
        if (sessionIds == null || sessionIds.isEmpty()) return Map.of();
        var result = new LinkedHashMap<String, SandboxSnapshotDoc>();
        for (var sessionId : sessionIds) {
            if (sessionId == null || sessionId.isBlank()) continue;
            var doc = findLatestAvailable(sessionId);
            if (doc != null) result.put(sessionId, doc);
        }
        return result;
    }

    List<SandboxSnapshotDoc> listExpired(ZonedDateTime now, int limit);

    List<SandboxSnapshotDoc> listBySession(String sessionId);

    boolean markAvailable(String id);

    void tombstone(String id);

    void delete(String id);
}
