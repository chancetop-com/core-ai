package ai.core.server.domain;

/**
 * Lightweight execution metadata shown in workflow node traces. Keep this small: detailed transcripts stay on the
 * child run/trace and are linked by id.
 *
 * @author Xander
 */
public class WorkflowNodeTraceMetadata {
    public String agentId;

    public String agentName;

    public String model;

    public String multiModalModel;

    public String childTraceId;

    public String childStatus;

    public TokenUsage tokenUsage;
}
