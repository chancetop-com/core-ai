package ai.core.api.server.run;

import core.framework.api.json.Property;

/**
 * @author Lim Chen
 */
public class StageLatenciesView {
    @Property(name = "queue_wait_ms")
    public Long queueWaitMs;

    @Property(name = "mcp_ms")
    public Long mcpMs;

    @Property(name = "decision_ms")
    public Long decisionMs;

    @Property(name = "llm_ms")
    public Long llmMs;

    @Property(name = "outcome_grade_ms")
    public Long outcomeGradeMs;

    @Property(name = "total_ms")
    public Long totalMs;
}
