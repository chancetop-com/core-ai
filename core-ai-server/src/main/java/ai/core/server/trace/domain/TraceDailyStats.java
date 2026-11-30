package ai.core.server.trace.domain;

import java.time.ZonedDateTime;

/**
 * Pre-aggregated daily token/cost stats per user and agent.
 * Populated by TraceDailyMaintenanceJob.
 *
 * @author cyril
 */
public class TraceDailyStats {
    public String id;

    public String userId;

    public String agentId;

    public ZonedDateTime date;

    public Long inputTokens;

    public Long outputTokens;

    public Long totalTokens;

    public Long cachedTokens;

    public Double costUsd;

    public Long callCount;

    public Double avgTotalTokens;

    public Double avgCostUsd;

    public Double p90TotalTokens;

    public Double p90CostUsd;

    public Long sessionCount;
}
