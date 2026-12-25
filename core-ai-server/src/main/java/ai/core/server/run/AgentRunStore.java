package ai.core.server.run;

import ai.core.server.domain.AgentRun;
import ai.core.server.domain.AgentRunArtifact;
import ai.core.server.domain.RunStatus;

import java.time.ZonedDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * @author stephen
 */
public interface AgentRunStore {
    Optional<AgentRun> get(String id);

    // id -> status for the existing runs among the given ids; missing ids are absent from the map
    Map<String, RunStatus> findStatuses(List<String> ids);

    Optional<AgentRun> findByIdempotencyKey(String idempotencyKey);

    void insert(AgentRun run);

    boolean insertIfIdempotencyAbsent(AgentRun run);

    void replace(AgentRun run);

    boolean rejectIfPending(AgentRun run);

    boolean deleteIfPending(String id);

    List<AgentRun> find(AgentRunQuery query);

    long count(AgentRunQuery query);

    Optional<AgentRun> findOne(AgentRunQuery query);

    boolean claimTraceId(String id, String traceId);

    boolean failIfUnfinished(String id, String error, ZonedDateTime completedAt);

    boolean reconcileIfUnfinished(String id, boolean completed, String output, String error, ZonedDateTime completedAt);

    boolean markRunningIfPending(String id, ZonedDateTime startedAt);

    boolean markWaitingApproval(AgentRun run);

    boolean markWaitingApproval(String id);

    boolean claimRunningFromWaiting(String id);

    boolean expireWaitingApproval(String id, String error, ZonedDateTime completedAt);

    boolean cancelIfUnfinished(String id, ZonedDateTime completedAt);

    boolean replaceIfUnfinished(AgentRun run);

    boolean appendArtifact(String id, AgentRunArtifact artifact);
}
