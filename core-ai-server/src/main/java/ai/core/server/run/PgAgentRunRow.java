package ai.core.server.run;

import core.framework.db.Column;

import java.time.ZonedDateTime;

/**
 * @author stephen
 */
public class PgAgentRunRow {
    @Column(name = "id")
    public String id;

    @Column(name = "agent_id")
    public String agentId;

    @Column(name = "user_id")
    public String userId;

    @Column(name = "triggered_by")
    public String triggeredBy;

    @Column(name = "status")
    public String status;

    @Column(name = "schedule_id")
    public String scheduleId;

    @Column(name = "trace_id")
    public String traceId;

    @Column(name = "idempotency_key")
    public String idempotencyKey;

    @Column(name = "parent_run_id")
    public String parentRunId;

    @Column(name = "parent_session_id")
    public String parentSessionId;

    @Column(name = "started_at")
    public ZonedDateTime startedAt;

    @Column(name = "queued_at")
    public ZonedDateTime queuedAt;

    @Column(name = "completed_at")
    public ZonedDateTime completedAt;

    @Column(name = "has_artifacts")
    public Boolean hasArtifacts;

    @Column(name = "output")
    public String output;

    @Column(name = "error")
    public String error;

    @Column(name = "outcome_evaluation")
    public String outcomeEvaluation;

    @Column(name = "stage_latencies_ms")
    public String stageLatenciesMs;

    @Column(name = "cached_tokens")
    public Long cachedTokens;

    @Column(name = "cost_usd")
    public Double costUsd;

    @Column(name = "budget_exhausted")
    public Boolean budgetExhausted;

    @Column(name = "data")
    public String data;
}

