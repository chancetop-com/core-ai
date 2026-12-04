package ai.core.server.gateway;

import ai.core.server.hub.HubCallAuditService;
import ai.core.server.user.UserStore;
import core.framework.web.WebContext;

/**
 * Wires a real {@link GatewayCallAuditService} over mocked collaborators for tests outside this
 * package, whose injected fields are package-private.
 *
 * @author stephen
 */
public final class GatewayCallAuditTestSupport {
    public static GatewayCallAuditService service(HubCallAuditService auditService, UserStore userStore, WebContext webContext) {
        var service = new GatewayCallAuditService();
        service.auditService = auditService;
        service.userStore = userStore;
        service.webContext = webContext;
        return service;
    }

    private GatewayCallAuditTestSupport() {
    }
}