package ai.core.api.server.run;

import ai.core.api.server.approval.PendingApprovalView;
import core.framework.api.json.Property;
import core.framework.api.validate.NotNull;

import java.util.Map;

/**
 * Result of a synchronous agent call. {@code status} is the only outcome signal: {@code output} carries what
 * the agent produced and {@code error} why it stopped short, and either may be empty. A run still PENDING or
 * RUNNING when the wait ran out is returned with its {@code run_id} so the caller can poll it.
 *
 * @author Xander
 */
public class AgentCallResponse {
    @NotNull
    @Property(name = "status")
    public RunStatus status;

    @Property(name = "output")
    public String output;

    @Property(name = "error")
    public String error;

    @Property(name = "token_usage")
    public Map<String, Long> tokenUsage;

    @Property(name = "trace_id")
    public String traceId;

    @Property(name = "outcome_evaluation")
    public OutcomeEvaluationView outcomeEvaluation;

    @Property(name = "stage_latencies_ms")
    public StageLatenciesView stageLatenciesMs;

    @Property(name = "cost_usd")
    public Double costUsd;

    @Property(name = "budget_exhausted")
    public Boolean budgetExhausted;

    @Property(name = "run_id")
    public String runId;

    @Property(name = "pending_approval")
    public PendingApprovalView pendingApproval;
}
