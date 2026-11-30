package ai.core.server;

import ai.core.server.costalert.CostAlertEventStore;
import ai.core.server.costalert.CostAlertRuleStore;
import ai.core.server.costalert.PgCostAlertEventStore;
import ai.core.server.costalert.PgCostAlertRuleStore;
import core.framework.module.Module;

/**
 * @author stephen
 */
public class CostAlertStoreModule extends Module {
    @Override
    protected void initialize() {
        bind(CostAlertRuleStore.class, bind(PgCostAlertRuleStore.class));
        bind(CostAlertEventStore.class, bind(PgCostAlertEventStore.class));
    }
}
