package ai.core.server;

import ai.core.server.channel.ChannelConfigStore;
import ai.core.server.channel.PgChannelConfigStore;
import ai.core.server.channel.openclaw.OcgConfigStore;
import ai.core.server.channel.openclaw.PgOcgConfigStore;
import core.framework.module.Module;

/**
 * @author stephen
 */
public class ChannelStoreModule extends Module {
    @Override
    protected void initialize() {
        bind(ChannelConfigStore.class, bind(PgChannelConfigStore.class));
        bind(OcgConfigStore.class, bind(PgOcgConfigStore.class));
    }
}
