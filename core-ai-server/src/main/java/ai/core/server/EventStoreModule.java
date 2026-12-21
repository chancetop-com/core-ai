package ai.core.server;

import ai.core.event.EventDeliveryStore;
import ai.core.event.EventStore;
import ai.core.event.EventSubscriptionStore;
import ai.core.server.event.AgentRunLifecycleTransitions;
import ai.core.server.event.PgEventCountRow;
import ai.core.server.event.PgEventDeliveryRow;
import ai.core.server.event.PgEventDeliveryStore;
import ai.core.server.event.PgEventLogRow;
import ai.core.server.event.PgEventSeqRow;
import ai.core.server.event.PgEventStore;
import ai.core.server.event.PgEventSubscriptionRow;
import ai.core.server.event.PgEventSubscriptionStore;
import core.framework.module.Module;

/**
 * Registers PostgreSQL row views, event stores, and {@link AgentRunLifecycleTransitions} early in
 * server startup so run producers can inject the transitions gateway directly.
 *
 * @author stephen
 */
public class EventStoreModule extends Module {
    @Override
    protected void initialize() {
        db().view(PgEventLogRow.class);
        db().view(PgEventSubscriptionRow.class);
        db().view(PgEventDeliveryRow.class);
        db().view(PgEventSeqRow.class);
        db().view(PgEventCountRow.class);

        var eventStore = bind(PgEventStore.class);
        bind(EventStore.class, eventStore);
        var subscriptionStore = bind(PgEventSubscriptionStore.class);
        bind(EventSubscriptionStore.class, subscriptionStore);
        var deliveryStore = bind(PgEventDeliveryStore.class);
        bind(EventDeliveryStore.class, deliveryStore);
        bind(AgentRunLifecycleTransitions.class);
    }
}
