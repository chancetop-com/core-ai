package ai.core.server.run;

import ai.core.server.domain.AgentRunRequestRecord;

import java.time.ZonedDateTime;
import java.util.Optional;

/**
 * @author Lim Chen
 */
public interface AgentRunIdempotencyStore {
    boolean tryInsert(AgentRunRequestRecord request);

    Optional<AgentRunRequestRecord> find(String callerUserId, String agentId, String idempotencyKey);

    boolean replaceIfExpired(AgentRunRequestRecord request, ZonedDateTime now);

    boolean deleteByKeyAndRunId(String callerUserId, String agentId, String idempotencyKey, String runId);

    int deleteExpired(ZonedDateTime now);
}
