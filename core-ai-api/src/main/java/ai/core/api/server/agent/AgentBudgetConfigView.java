package ai.core.api.server.agent;

import core.framework.api.json.Property;

/**
 * @author Lim Chen
 */
public class AgentBudgetConfigView {
    @Property(name = "max_tokens")
    public Long maxTokens;

    @Property(name = "max_output_tokens")
    public Long maxOutputTokens;

    @Property(name = "max_cost_usd")
    public Double maxCostUsd;

    @Property(name = "max_time_seconds")
    public Long maxTimeSeconds;
}
