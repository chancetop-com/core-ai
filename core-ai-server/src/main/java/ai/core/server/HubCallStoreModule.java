package ai.core.server;

import ai.core.server.hub.HubCallCleanupJob;
import ai.core.server.hub.HubCallStore;
import ai.core.server.hub.PgHubCallStore;
import core.framework.module.Module;

import java.time.Duration;

/**
 * @author stephen
 */
public class HubCallStoreModule extends Module {
    @Override
    protected void initialize() {
        bind(HubCallStore.class, bind(PgHubCallStore.class));
        schedule().fixedRate("hub-call-cleanup", bind(HubCallCleanupJob.class), Duration.ofHours(24));
    }
}
