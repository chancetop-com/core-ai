package ai.core.api.server.gateway;

import core.framework.api.json.Property;

/**
 * Circuit-breaker thresholds protecting official pools from sustained external overflow quota failures.
 *
 * @author stephen
 */
public class GatewayOverflowCircuitBreakerView {
    @Property(name = "consecutiveQuotaFailures")
    public Integer consecutiveQuotaFailures;

    @Property(name = "openMinutes")
    public Integer openMinutes;
}
