package ai.core.server.domain;

import java.time.ZonedDateTime;
import java.util.List;

/**
 * Cached cost snapshot stored on the {@link Project} document. Recalculated by the stats refresh
 * job whenever the project is marked dirty (members changed, attribution advanced, analysis ran) —
 * the stats API reads this snapshot instead of aggregating traces per request.
 *
 * @author stephen
 */
public class ProjectStatsData {
    public Long totalTokens;

    public Double totalCostUsd;

    public Long traceCount;

    public List<ProjectStatsItem> byAgent;

    public List<ProjectStatsItem> bySubject;

    // per-subject breakdown (totals + by agent) so the subject page reads the same cache
    public List<ProjectSubjectStats> subjects;

    public ZonedDateTime computedAt;
}
