package ai.core.api.server.evaluation.response;

import core.framework.api.json.Property;

import java.time.ZonedDateTime;

/**
 * Per-turn execution record for a multi-turn evaluation trial.
 *
 * @author stephen
 */
public class EvalTrialTurnView {
    @Property(name = "id")
    public String id;

    @Property(name = "turn_index")
    public Integer turnIndex;

    @Property(name = "user_message")
    public String userMessage;

    @Property(name = "user_source")
    public String userSource;

    @Property(name = "agent_run_id")
    public String agentRunId;

    @Property(name = "execution_result")
    public String executionResult;

    @Property(name = "agent_output")
    public String agentOutput;

    @Property(name = "simulator_signal")
    public String simulatorSignal;

    @Property(name = "simulator_reason")
    public String simulatorReason;

    @Property(name = "error")
    public String error;

    @Property(name = "created_at")
    public ZonedDateTime createdAt;

    @Property(name = "completed_at")
    public ZonedDateTime completedAt;
}
