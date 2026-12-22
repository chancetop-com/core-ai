package ai.core.server.domain;

/**
 * @author Lim Chen
 */
public class StageLatenciesRecord {
    public Long queueWaitMs;

    public Long mcpMs;

    public Long decisionMs;

    public Long llmMs;

    public Long outcomeGradeMs;

    public Long totalMs;
}
