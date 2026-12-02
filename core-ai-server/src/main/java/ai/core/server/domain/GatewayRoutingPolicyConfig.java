package ai.core.server.domain;

import java.util.List;

/**
 * Stored gateway traffic-plane routing policy document.
 *
 * @author stephen
 */
public class GatewayRoutingPolicyConfig {
    public Boolean enabled;

    public List<String> scopedEndpoints;

    public List<GatewayPlaneRule> planes;

    public List<String> quotaErrorKeywords;

    public GatewayOverflowCircuitBreakerConfig overflowCircuitBreaker;
}
