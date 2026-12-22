package ai.core.server.domain;

import core.framework.api.validate.NotNull;

import java.time.ZonedDateTime;
import java.util.List;

/**
 * @author stephen
 */
public class AgentRun {
    public String id;

    @NotNull
    public String agentId;

    @NotNull
    public String userId;

    @NotNull
    public TriggerType triggeredBy;

    @NotNull
    public RunStatus status;

    public String input;

    public String output;

    public List<TranscriptEntry> transcript;

    public List<AgentRunArtifact> artifacts;

    public TokenUsage tokenUsage;

    public OutcomeEvaluationRecord outcomeEvaluation;

    public StageLatenciesRecord stageLatenciesMs;

    public Double costUsd;

    public Boolean budgetExhausted;

    public String error;

    public String errorStack;

    public String scheduleId;

    public String traceId;

    public String idempotencyKey;

    public transient String requestKeyHash;

    public String parentRunId;

    public String parentSessionId;

    @NotNull
    public ZonedDateTime startedAt;

    // time the run was accepted; started_at is when a pool thread actually picked it up, so the
    // difference is the queue wait the admission limits are tuned against
    public ZonedDateTime queuedAt;

    public ZonedDateTime completedAt;
}
