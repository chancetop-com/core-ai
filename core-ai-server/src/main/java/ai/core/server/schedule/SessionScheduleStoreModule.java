package ai.core.server.schedule;

import ai.core.schedule.ScheduledTaskStore;
import core.framework.module.Module;

/**
 * @author stephen
 */
public class SessionScheduleStoreModule extends Module {
    @Override
    protected void initialize() {
        var store = bind(PgScheduledTaskStore.class);
        bind(SessionScheduleStore.class, store);
        bind(ScheduledTaskStore.class, store);
    }
}
