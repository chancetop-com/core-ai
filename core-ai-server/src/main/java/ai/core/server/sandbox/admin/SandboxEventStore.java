package ai.core.server.sandbox.admin;

import java.time.ZonedDateTime;
import java.util.List;
import java.util.Map;

/**
 * @author xander
 */
public interface SandboxEventStore {
    void insert(PgSandboxEventRow row);

    List<PgSandboxEventRow> query(SandboxEventQuery query);

    long count(SandboxEventQuery query);

    Map<String, PgSandboxEventRow> latestFailureBySandboxIds(List<String> sandboxIds);

    Map<String, Long> countFailuresByCodeSince(ZonedDateTime since);

    long countByEventTypeSince(String eventType, ZonedDateTime since);

    int deleteOlderThan(ZonedDateTime cutoff);
}
