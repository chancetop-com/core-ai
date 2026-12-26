package ai.core.api.server.foryou;

import core.framework.api.json.Property;

/**
 * Token usage of one UTC hour inside a single-day range.
 *
 * @author xander
 */
public class ForYouHourlyUsageView {
    @Property(name = "hour")
    public String hour;

    @Property(name = "input_tokens")
    public Long inputTokens;

    @Property(name = "output_tokens")
    public Long outputTokens;

    @Property(name = "total_tokens")
    public Long totalTokens;

    @Property(name = "cached_tokens")
    public Long cachedTokens;

    @Property(name = "cost_usd")
    public Double costUsd;
}
