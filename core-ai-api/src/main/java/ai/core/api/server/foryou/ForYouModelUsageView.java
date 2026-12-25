package ai.core.api.server.foryou;

import core.framework.api.json.Property;

/**
 * Token usage of one model over the requested range.
 *
 * @author xander
 */
public class ForYouModelUsageView {
    @Property(name = "model")
    public String model;

    @Property(name = "call_count")
    public Long callCount;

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
