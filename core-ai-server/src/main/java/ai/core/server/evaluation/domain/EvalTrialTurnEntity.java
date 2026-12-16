package ai.core.server.evaluation.domain;

import java.time.ZonedDateTime;

/**
 * Durable per-turn record for a multi-turn evaluation trial.
 *
 * @author stephen
 */
public class EvalTrialTurnEntity {
    public String id;
    public String trialId;
    public Integer turnIndex;
    public String userMessage;
    public String userSource;
    public String agentRunId;
    public EvalEnums.ExecutionResult executionResult;
    public String agentOutput;
    public String turnTraceJson;
    public String usageJson;
    public String simulatorUsageJson;
    public String simulatorSignal;
    public String simulatorReason;
    public String error;
    public ZonedDateTime createdAt;
    public ZonedDateTime completedAt;
}
