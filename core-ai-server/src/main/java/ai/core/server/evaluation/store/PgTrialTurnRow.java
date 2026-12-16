package ai.core.server.evaluation.store;

import core.framework.db.Column;

import java.time.ZonedDateTime;

/**
 * PostgreSQL row projection for {@code app.eval_trial_turns}.
 *
 * @author stephen
 */
public class PgTrialTurnRow {
    @Column(name = "id")
    public String id;
    @Column(name = "trial_id")
    public String trialId;
    @Column(name = "turn_index")
    public Integer turnIndex;
    @Column(name = "user_message")
    public String userMessage;
    @Column(name = "user_source")
    public String userSource;
    @Column(name = "agent_run_id")
    public String agentRunId;
    @Column(name = "execution_result")
    public String executionResult;
    @Column(name = "agent_output")
    public String agentOutput;
    @Column(name = "turn_trace_json")
    public String turnTraceJson;
    @Column(name = "usage_json")
    public String usageJson;
    @Column(name = "simulator_usage_json")
    public String simulatorUsageJson;
    @Column(name = "simulator_signal")
    public String simulatorSignal;
    @Column(name = "simulator_reason")
    public String simulatorReason;
    @Column(name = "error")
    public String error;
    @Column(name = "created_at")
    public ZonedDateTime createdAt;
    @Column(name = "completed_at")
    public ZonedDateTime completedAt;
}
