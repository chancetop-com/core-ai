package ai.core.api.server.run;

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

    @Property(name = "run_id")
    public String runId;
}
