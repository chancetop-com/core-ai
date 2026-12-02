package ai.core.api.server.gateway;

import core.framework.api.web.service.GET;
import core.framework.api.web.service.PUT;
import core.framework.api.web.service.Path;

/**
 * Admin endpoints for reading and updating the gateway traffic-plane routing policy.
 *
 * @author stephen
 */
public interface GatewayRoutingPolicyWebService {
    @GET
    @Path("/api/gateway/routing-policy")
    GatewayRoutingPolicyView get();

    @PUT
    @Path("/api/gateway/routing-policy")
    GatewayRoutingPolicyView update(GatewayRoutingPolicyRequest request);
}
