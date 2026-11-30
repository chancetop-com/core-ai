package ai.core.server;

import ai.core.server.notification.NotificationStore;
import ai.core.server.notification.PgNotificationStore;
import core.framework.module.Module;

/**
 * @author stephen
 */
public class NotificationStoreModule extends Module {
    @Override
    protected void initialize() {
        bind(NotificationStore.class, bind(PgNotificationStore.class));
    }
}
