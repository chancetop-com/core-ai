package ai.core.server;

import core.framework.async.Task;
import core.framework.internal.log.LogManager;
import core.framework.internal.module.ModuleContext;
import core.framework.module.DBConfig;
import core.framework.module.Module;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;

/**
 * @author stephen
 */
class PostgresModuleTest {
    @Test
    void registersTheViewTraceDbCheckReadsMaxConnectionsInto() {
        var module = new RecordingPostgresModule(Map.of(
            "sys.store.mode", "pg",
            "sys.db.url", "jdbc:postgresql://127.0.0.1:1/core_ai",
            "sys.db.user", "core_ai",
            "sys.db.password", "core_ai"
        ));

        module.initializeModule();

        assertTrue(module.views.contains(PgStartupRow.class), "views=" + module.views);
        // TraceDbCheck reads max_connections on the main database when the trace database is dedicated, and
        // core-ng reports an unregistered view as java.lang.Error, which fails the startup (#168)
        assertTrue(module.views.contains(PgSettingRow.class), "views=" + module.views);
    }

    private static final class RecordingPostgresModule extends PostgresModule {
        private final DBConfig config = mock(DBConfig.class);
        private final List<Class<?>> views = new ArrayList<>();

        private RecordingPostgresModule(Map<String, String> properties) {
            context = new ModuleContext(new LogManager());
            properties.forEach(context.propertyManager.properties::set);
            doAnswer(invocation -> {
                views.add(invocation.getArgument(0));
                return null;
            }).when(config).view(any());
        }

        private void initializeModule() {
            initialize();
        }

        @Override
        public DBConfig db() {
            return config;
        }

        // the trace module is a separate module; only the main datasource views are asserted here
        @Override
        protected void load(Module module) {
        }

        @Override
        public <T> T bind(Type type, String name, T instance) {
            return instance;
        }

        @Override
        public void onStartup(Task task) {
        }
    }
}
