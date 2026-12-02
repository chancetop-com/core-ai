package ai.core.api.server.gateway;

import core.framework.api.json.Property;

import java.util.List;

/**
 * Gateway traffic-plane routing policy view.
 *
 * @author stephen
 */
public class GatewayRoutingPolicyView {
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
