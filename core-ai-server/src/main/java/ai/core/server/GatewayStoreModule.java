package ai.core.server;

import ai.core.server.gateway.GatewayModelStore;
import ai.core.server.gateway.GatewayProviderStore;
import ai.core.server.gateway.GatewayRoutingPolicyStore;
import ai.core.server.gateway.PgGatewayModelStore;
import ai.core.server.gateway.PgGatewayProviderStore;
import ai.core.server.gateway.PgGatewayRoutingPolicyStore;
import core.framework.module.Module;

/**
 * Binds gateway model/provider stores before settings, routing and trace modules inject them.
 *
 * @author stephen
 */
public class GatewayStoreModule extends Module {
    @Override
    protected void initialize() {
        bind(GatewayProviderStore.class, bind(PgGatewayProviderStore.class));
        bind(GatewayModelStore.class, bind(PgGatewayModelStore.class));
        bind(GatewayRoutingPolicyStore.class, bind(PgGatewayRoutingPolicyStore.class));
    }
}
