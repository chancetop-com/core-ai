package ai.core.server;

import ai.core.server.run.AgentRunStore;
import ai.core.server.run.PgAgentRunStore;
import core.framework.module.Module;

/**
 * @author stephen
 */
public class AgentRunStoreModule extends Module {
    @Override
    protected void initialize() {
        bind(AgentRunStore.class, bind(PgAgentRunStore.class));
    }
}
