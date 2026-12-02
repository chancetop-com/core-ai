package ai.core.server.gateway;

import ai.core.server.domain.GatewayRoutingPolicyConfig;

import java.util.Optional;

/**
 * Persistence contract for the singleton gateway traffic-plane routing policy.
 *
 * @author stephen
 */
public interface GatewayRoutingPolicyStore {
    Optional<GatewayRoutingPolicyConfig> get();

    void save(GatewayRoutingPolicyConfig policy);
}
