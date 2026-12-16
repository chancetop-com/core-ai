package ai.core.server.workspace;

import core.framework.internal.db.DatabaseImpl;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WorkspaceServiceTest {

    @Test
    void disabledServiceFailsClosedWithoutTouchingPostgresStores() {
        var config = new WorkspaceConfig();
        config.enabled = false;
        var service = new WorkspaceService(new WorkspaceStores(null, null, null, null, null, null), null, null, config, Runnable::run);

        assertFalse(service.enabled());
        var error = assertThrows(WorkspaceException.class, () -> service.list("user-1"));
        assertEquals(WorkspaceException.UNSUPPORTED, error.errorCode);
        var wake = assertThrows(WorkspaceException.class, () -> service.wake("user-1", "workspace-1"));
        assertEquals(WorkspaceException.UNSUPPORTED, wake.errorCode);
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "CORE_AI_PG_TEST_URL", matches = ".+")
    void concurrentPostgresClaimsHaveOneWinnerAndRollbackBindingOnFailedPublication() throws Exception {
        var database = new DatabaseImpl("workspace-wake-test");
        var url = System.getenv("CORE_AI_PG_TEST_URL");
        database.url(url);
        database.user = System.getenv().getOrDefault("CORE_AI_PG_TEST_USER", "core_ai");
        database.password = System.getenv().getOrDefault("CORE_AI_PG_TEST_PASSWORD", "core_ai");
        database.view(PgWorkspaceRow.class);
        database.view(PgWorkspaceBindingRow.class);
        try (var connection = DriverManager.getConnection(url, database.user, database.password);
             var statement = connection.createStatement()) {
            var migrations = Path.of("core-ai-server-db-migration/src/main/resources/db/migration");
            if (!Files.isDirectory(migrations)) migrations = Path.of("..").resolve(migrations);
            var ddl = Files.readString(migrations.resolve("V52__persistent_workspace.sql"));
            statement.execute("CREATE SCHEMA IF NOT EXISTS app");
            statement.execute(ddl.substring(0, ddl.indexOf("ALTER TABLE app.chat_sessions")));
            statement.execute(Files.readString(migrations.resolve("V61__workspace_bootstrap.sql")));
            verifyConcurrentClaims(database);
        } finally {
            database.close();
        }
    }

    private void verifyConcurrentClaims(DatabaseImpl database) throws Exception {
        var workspace = WorkspaceRecord.create("user-" + UUID.randomUUID(), "test", null);
        var store = new PgWorkspaceStore();
        store.database = database;
        var bindings = new PgWorkspaceBindingStore();
        bindings.database = database;
        var id = workspace.id;
        assertTrue(store.insertIfAbsent(workspace));
        var barrier = new CyclicBarrier(2);
        Callable<Boolean> claim = () -> {
            var replica = new PgWorkspaceStore();
            replica.database = database;
            var snapshot = replica.get(id).orElseThrow();
            barrier.await(5, TimeUnit.SECONDS);
            return replica.transitionRuntime(id, snapshot.runtimeGeneration, snapshot.runtimeStatus,
                    () -> replica.updateRuntimeState(id, WorkspaceRuntimeStatus.PROVISIONING, 1L, null, null));
        };
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            var first = workers.submit(claim);
            var second = workers.submit(claim);
            assertTrue(first.get(10, TimeUnit.SECONDS) ^ second.get(10, TimeUnit.SECONDS));
        }
        assertThrows(IllegalStateException.class, () -> store.transitionRuntime(id, 1, WorkspaceRuntimeStatus.PROVISIONING, () -> {
            bindings.upsert(WorkspaceBindingRecord.create(id, "sandbox", "fake", 1L));
            store.updateRuntimeState(id, WorkspaceRuntimeStatus.READY, 1L, null, null);
            throw new IllegalStateException("fail transaction");
        }));
        assertTrue(bindings.get(id).isEmpty());
        assertTrue(store.transitionRuntime(id, 1, WorkspaceRuntimeStatus.PROVISIONING,
                () -> store.updateRuntimeState(id, WorkspaceRuntimeStatus.ERROR, 1L, WorkspaceException.WAKE_FAILED, "timeout")));
        assertFalse(store.transitionRuntime(id, 1, WorkspaceRuntimeStatus.PROVISIONING,
                () -> store.updateRuntimeState(id, WorkspaceRuntimeStatus.READY, 1L, null, null)));
        store.update(workspace);
        store.updateVolumeState(id, WorkspaceVolumeStatus.READY, 0L, null, null);
        var failed = store.get(id).orElseThrow();
        assertEquals(WorkspaceRuntimeStatus.ERROR, failed.runtimeStatus);
        assertEquals(1L, failed.runtimeGeneration);
        assertEquals("timeout", failed.errorMessage);
    }
}
