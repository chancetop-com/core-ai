package ai.core.server.domain;

/**
 * One aggregated row of the cached project cost snapshot. {@code groupId} is an agent id when the
 * row belongs to {@code byAgent}, or a subject id when it belongs to {@code bySubject}.
 *
 * @author stephen
 */
public class ProjectStatsItem {
    public String groupId;

    public String name;

    public Long totalTokens;

    public Double totalCostUsd;

    public Long traceCount;
}
