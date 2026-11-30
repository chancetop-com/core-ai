package ai.core.server;

import ai.core.server.memory.AgentMemoryStore;
import ai.core.server.memory.PgAgentMemoryStore;
import ai.core.server.memory.experiment.AgentMemoryExperimentStore;
import ai.core.server.memory.experiment.PgAgentMemoryExperimentStore;
import core.framework.module.Module;

/**
 * @author stephen
 */
public class AgentMemoryStoreModule extends Module {
    @Override
    protected void initialize() {
        bind(AgentMemoryStore.class, bind(PgAgentMemoryStore.class));
        bind(AgentMemoryExperimentStore.class, bind(PgAgentMemoryExperimentStore.class));
    }
}
