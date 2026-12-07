package ai.core.api.server.gateway;

import core.framework.api.json.Property;

import java.util.List;

/**
 * Cross-pool overflow activity over a recent window, plus the live state of the guardrails that bound it.
 * Drives the admin console's overflow banner and the daily summary.
 *
 * @author stephen
 */
public class GatewayOverflowStatsView {
    @Property(name = "windowMinutes")
    public Integer windowMinutes;

    /** Traces served by an overflow pool inside the window. */
    @Property(name = "overflowCount")
    public Long overflowCount;

    /** Overflow counts grouped by {@code gateway.fallback_reason}, highest first. */
    @Property(name = "byReason")
    public List<GatewayOverflowReasonCountView> byReason;

    /** Timestamp of the most recent overflow inside the window, null when there was none. */
    @Property(name = "lastOverflowAt")
    public String lastOverflowAt;

    /** Whether the EXTERNAL plane currently allows cross-pool overflow. */
    @Property(name = "overflowEnabled")
    public Boolean overflowEnabled;

    /** Live circuit-breaker state of this pod; null when the runtime breaker is not wired. */
    @Property(name = "circuitBreaker")
    public GatewayOverflowBreakerStateView circuitBreaker;
}
