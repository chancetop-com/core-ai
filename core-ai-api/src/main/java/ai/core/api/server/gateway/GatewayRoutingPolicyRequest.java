package ai.core.api.server.gateway;

import core.framework.api.json.Property;

import java.util.List;

/**
 * Request payload for updating the gateway traffic-plane routing policy.
 *
 * @author stephen
 */
public class GatewayRoutingPolicyRequest {
    @Property(name = "enabled")
    public Boolean enabled;

    @Property(name = "scopedEndpoints")
    public List<String> scopedEndpoints;

    @Property(name = "planes")
    public List<GatewayPlaneRuleView> planes;

    @Property(name = "quotaErrorKeywords")
    public List<String> quotaErrorKeywords;

    @Property(name = "overflowCircuitBreaker")
    public GatewayOverflowCircuitBreakerView overflowCircuitBreaker;
}
