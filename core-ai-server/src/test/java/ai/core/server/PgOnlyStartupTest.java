package ai.core.server;

import core.framework.async.Task;
import core.framework.db.Database;
import core.framework.internal.log.LogManager;
import core.framework.internal.module.Config;
import core.framework.internal.module.ModuleContext;
import core.framework.module.Module;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Proves that a PostgreSQL deployment never configures the Mongo client: no MongoConfig, no Mongo bean
 * and no Mongo probe are requested during startup. This is the regression guard for P2 runtime
 * decoupling.
 *
 * @author stephen
 */
class MongoStartupPathTest {
    @Test
    void pgModeStartupNeverTouchesMongo() {
        var app = new PgModeApp();

        app.initialize();
        for (var task : app.startupTasks) {
            assertDoesNotThrow(task::execute);
        }

        assertTrue(app.configured.isEmpty(), "pg startup must not configure any external store, configured=" + app.configured);
        assertTrue(app.beanRequests.stream().noneMatch(type -> "Mongo".equals(type.getSimpleName())),
            "pg startup must not resolve a Mongo bean, requests=" + app.beanRequests);
    }

    private static final class PgModeApp extends ServerApp {
        private final List<Class<?>> configured = new ArrayList<>();
        private final List<Class<?>> beanRequests = new ArrayList<>();
        private final List<Task> startupTasks = new ArrayList<>();

        PgModeApp() {
            context = new ModuleContext(new LogManager());
            context.propertyManager.properties.set("sys.store.mode", "pg");
            var database = mock(Database.class);
            var row = new PgStartupRow();
            row.ok = 1;
            when(database.selectOne(any(), any())).thenReturn(Optional.of(row));
            context.bind(Database.class, null, database);
        }

        @Override
        protected void load(Module module) {
        }

        @Override
        public void loadProperties(String classpath) {
        }

        @Override
        public void onStartup(Task task) {
            startupTasks.add(task);
        }

        @Override
        public <T extends Config> T config(Class<T> configClass) {
            configured.add(configClass);
            throw new AssertionError("unexpected store config in pg mode: " + configClass.getName());
        }

        @Override
        public <T> T bean(Class<T> beanClass) {
            beanRequests.add(beanClass);
            return super.bean(beanClass);
        }
    }
}
