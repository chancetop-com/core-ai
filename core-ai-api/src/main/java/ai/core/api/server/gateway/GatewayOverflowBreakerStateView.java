package ai.core.api.server.gateway;

import core.framework.api.json.Property;

/**
 * Live state of the overflow circuit breaker. Cooldown and breaker state is per-pod JVM memory by design
 * (design §3.3), so this reflects the pod that served the request, not a cluster-wide value.
 *
 * @author stephen
 */
public class GatewayOverflowBreakerStateView {
    /** CLOSED, OPEN or HALF_OPEN. */
    @Property(name = "state")
    public String state;

    @Property(name = "consecutiveQuotaFailures")
    public Integer consecutiveQuotaFailures;

    /** Configured threshold that opens the breaker. */
    @Property(name = "threshold")
    public Integer threshold;

    @Property(name = "openMinutes")
    public Integer openMinutes;
}
