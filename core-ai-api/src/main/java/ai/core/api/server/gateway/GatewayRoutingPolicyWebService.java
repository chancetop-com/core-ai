package ai.core.api.server.gateway;

import core.framework.api.web.service.GET;
import core.framework.api.web.service.POST;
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

    /** Cross-pool overflow activity over a recent window, plus the live guardrail state. */
    @GET
    @Path("/api/gateway/routing-policy/overflow/stats")
    GatewayOverflowStatsView overflowStats(GatewayOverflowStatsRequest request);

    /** One-click guardrail: stops the EXTERNAL plane from crossing pools, leaving the rest of the policy intact. */
    @POST
    @Path("/api/gateway/routing-policy/overflow/disable")
    GatewayRoutingPolicyView disableOverflow();

    /** Plans the attempt chain for a plane/model/endpoint without calling any upstream. */
    @GET
    @Path("/api/gateway/routing-policy/preview")
    GatewayRoutePreviewView preview(GatewayRoutePreviewRequest request);
}
