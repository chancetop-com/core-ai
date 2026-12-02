package ai.core.server.gateway;

import ai.core.server.domain.GatewayRoutingPolicyConfig;
import ai.core.server.pg.PgDocumentStore;
import core.framework.db.Database;
import core.framework.inject.Inject;

import java.util.Optional;

/**
 * PostgreSQL JSONB store for the singleton {@code app.gateway_routing_policy} row.
 *
 * @author stephen
 */
public class PgGatewayRoutingPolicyStore implements GatewayRoutingPolicyStore {
    static final String SINGLETON_ID = "default";
    private static final String TABLE = "app.gateway_routing_policy";

    @Inject
    Database database;

    private PgDocumentStore<GatewayRoutingPolicyConfig> store() {
        return new PgDocumentStore<>(database, TABLE, GatewayRoutingPolicyConfig.class, ignored -> SINGLETON_ID);
    }

    @Override
    public Optional<GatewayRoutingPolicyConfig> get() {
        return store().get(SINGLETON_ID);
    }

    @Override
    public void save(GatewayRoutingPolicyConfig policy) {
        var documentStore = store();
        if (!documentStore.insertIfAbsent(policy)) {
            documentStore.replace(policy);
        }
    }
}
