package ai.core.server.trace.domain;

import java.time.ZonedDateTime;

/**
 * Pre-aggregated daily token/cost stats with fine-grained grouping for admin analytics dashboard.
 * Grouped by (user_id, agent_id, source, model, provider_id, date).
 * Populated by TraceDailyMaintenanceService alongside trace_daily_stats.
 *
 * @author core-ai
 */
public class AnalyticsDailyStats {
    public String id;           // "{userId}::{agentId}::{source}::{model}::{providerId}::{date}"

    public String userId;

    public String agentId;

    public String agentName;   // denormalized for display

    public String source;

    public String model;

    public String providerId;

    public String providerName;

    public ZonedDateTime date;

    public Long inputTokens;

    public Long outputTokens;

    public Long totalTokens;

    public Long cachedTokens;

    public Double costUsd;

    public Long callCount;

    public Double avgInputTokens;

    public Double avgOutputTokens;

    public Double avgTotalTokens;

    public Double avgCostUsd;

    public Long maxTotalTokens;

    public Double maxCostUsd;

    public Double p90TotalTokens;

    public Double p90CostUsd;

    public Long sessionCount;
}
