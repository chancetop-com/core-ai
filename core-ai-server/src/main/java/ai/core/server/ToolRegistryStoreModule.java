package ai.core.server;

import ai.core.server.tool.PgToolRegistryStore;
import ai.core.server.tool.ToolRegistryStore;
import core.framework.module.Module;

/**
 * @author stephen
 */
public class ToolRegistryStoreModule extends Module {
    @Override
    protected void initialize() {
        bind(ToolRegistryStore.class, bind(PgToolRegistryStore.class));
    }
}
