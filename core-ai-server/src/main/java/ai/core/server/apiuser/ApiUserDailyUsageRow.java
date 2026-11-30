package ai.core.server.apiuser;

/**
 * Aggregation view for API user daily usage: $group emits the UTC day string as _id.
 *
 * @author core-ai
 */
public class ApiUserDailyUsageRow {
    public String day;

    public Long totalTokens;

    public Long inputTokens;

    public Long outputTokens;

    public Long cachedTokens;

    public Double costUsd;

    public Long callCount;
}
