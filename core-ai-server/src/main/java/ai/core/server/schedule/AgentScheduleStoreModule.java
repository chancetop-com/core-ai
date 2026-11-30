package ai.core.server.schedule;

import core.framework.module.Module;

/**
 * @author stephen
 */
public class AgentScheduleStoreModule extends Module {
    @Override
    protected void initialize() {
        bind(AgentScheduleStore.class, bind(PgAgentScheduleStore.class));
    }
}
