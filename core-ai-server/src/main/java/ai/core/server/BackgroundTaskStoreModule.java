package ai.core.server;

import ai.core.server.task.BackgroundTaskStore;
import ai.core.server.task.PgBackgroundTaskStore;
import core.framework.module.Module;

/**
 * @author stephen
 */
public class BackgroundTaskStoreModule extends Module {
    @Override
    protected void initialize() {
        bind(BackgroundTaskStore.class, bind(PgBackgroundTaskStore.class));
    }
}
