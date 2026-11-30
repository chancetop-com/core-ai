package ai.core.server.domain;

import java.util.List;

/**
 * Cached per-subject cost breakdown (totals + by agent), stored inside {@link ProjectStatsData}.
 *
 * @author stephen
 */
public class ProjectSubjectStats {
    public String subjectId;

    public Long totalTokens;

    public Double totalCostUsd;

    public Long traceCount;

    public List<ProjectStatsItem> byAgent;
}
