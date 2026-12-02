package ai.core.server.gateway;

import ai.core.api.server.gateway.GatewayRoutingPolicyRequest;
import ai.core.api.server.gateway.GatewayRoutingPolicyView;
import ai.core.api.server.gateway.GatewayRoutingPolicyWebService;
import ai.core.server.rbac.PermissionCodes;
import ai.core.server.rbac.PermissionsRequired;
import ai.core.server.web.auth.AuthContext;
import core.framework.inject.Inject;
import core.framework.web.WebContext;

/**
 * Admin web service implementation for gateway traffic-plane routing policy.
 *
 * @author stephen
 */
public class GatewayRoutingPolicyWebServiceImpl implements GatewayRoutingPolicyWebService {
    @Inject
    GatewayRoutingPolicyService routingPolicyService;

    @Inject
    WebContext webContext;

    @Override
    @PermissionsRequired(PermissionCodes.GATEWAY_MANAGE)
    public GatewayRoutingPolicyView get() {
        return routingPolicyService.get(AuthContext.userId(webContext));
    }

    @Override
    @PermissionsRequired(PermissionCodes.GATEWAY_MANAGE)
    public GatewayRoutingPolicyView update(GatewayRoutingPolicyRequest request) {
        return routingPolicyService.save(request, AuthContext.userId(webContext));
    }
}
