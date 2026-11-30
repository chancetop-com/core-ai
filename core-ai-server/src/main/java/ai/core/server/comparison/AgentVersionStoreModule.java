package ai.core.server.comparison;

import core.framework.module.Module;

/**
 * @author stephen
 */
public class AgentVersionStoreModule extends Module {
    @Override
    protected void initialize() {
        bind(AgentVersionStore.class, bind(PgAgentVersionStore.class));
    }
}
