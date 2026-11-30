package ai.core.server;

import ai.core.server.gateway.MediaJobStore;
import ai.core.server.gateway.PgMediaJobStore;
import core.framework.module.Module;

/**
 * @author stephen
 */
public class MediaJobStoreModule extends Module {
    @Override
    protected void initialize() {
        bind(MediaJobStore.class, bind(PgMediaJobStore.class));
    }
}
