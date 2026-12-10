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

    /**
     * Enabled providers that serve the scoped endpoints but have no pool assigned, i.e. the ones that would drop out
     * of routing if the policy were enabled. Providers serving none of the scoped endpoints are not listed.
     */
    @Property(name = "unpooledProviders")
    public List<String> unpooledProviders;

    @Property(name = "overflowCircuitBreaker")
    public GatewayOverflowCircuitBreakerView overflowCircuitBreaker;
}
