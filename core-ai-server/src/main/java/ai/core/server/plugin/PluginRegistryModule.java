package ai.core.server.plugin;

import ai.core.api.server.PluginRegistryWebService;
import core.framework.module.Module;

/**
 * Desktop plugin registry: a thin read/write surface over the plugin metadata store. Follows the
 * skill store; PostgreSQL is the only backend.
 *
 * @author stephen
 */
public class PluginRegistryModule extends Module {
    @Override
    protected void initialize() {
        bind(PluginRegistryStore.class, bind(PgPluginRegistryStore.class));
        bind(PluginRegistryService.class);
        api().service(PluginRegistryWebService.class, bind(PluginRegistryWebServiceImpl.class));
    }
}
