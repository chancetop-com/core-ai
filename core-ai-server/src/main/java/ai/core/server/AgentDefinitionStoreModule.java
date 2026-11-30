package ai.core.server;

import ai.core.server.agent.AgentDefinitionStore;
import ai.core.server.agent.PgAgentDefinitionStore;
import core.framework.module.Module;

/**
 * Binds the agent definition store before ProjectAttributionModule and SessionModule, both of which
 * resolve agent definitions during startup/configuration.
 *
 * @author stephen
 */
public class AgentDefinitionStoreModule extends Module {
    @Override
    protected void initialize() {
        bind(AgentDefinitionStore.class, bind(PgAgentDefinitionStore.class));
    }
}
