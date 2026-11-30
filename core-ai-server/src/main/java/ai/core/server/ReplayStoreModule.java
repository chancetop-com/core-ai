package ai.core.server;

import ai.core.server.replay.PgReplayExperimentStore;
import ai.core.server.replay.PgReplayRunStore;
import ai.core.server.replay.ReplayExperimentStore;
import ai.core.server.replay.ReplayRunStore;
import core.framework.module.Module;

/**
 * @author stephen
 */
public class ReplayStoreModule extends Module {
    @Override
    protected void initialize() {
        bind(ReplayExperimentStore.class, bind(PgReplayExperimentStore.class));
        bind(ReplayRunStore.class, bind(PgReplayRunStore.class));
    }
}
