package ai.core.server;

import core.framework.db.Database;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.BooleanSupplier;

/**
 * Startup probe for the stores that are actually configured. PostgreSQL is the business store; each
 * probe runs on its own virtual thread with a hard timeout because the client may block far longer than
 * its configured socket timeout.
 *
 * @author stephen
 */
public final class StartupDependencyCheck {
    private static final Logger LOGGER = LoggerFactory.getLogger(StartupDependencyCheck.class);
    private static final Duration TIMEOUT = Duration.ofSeconds(10);

    private final Database database;

    public StartupDependencyCheck(Database database) {
        this.database = database;
    }

    public void verify() {
        if (database == null) {
            throw new Error("no store dependency is configured");
        }
        verify("postgres", this::pingPostgres);
    }

    private void verify(String name, BooleanSupplier probe) {
        var result = new CompletableFuture<Boolean>();
        Thread.ofVirtual().name("startup-dependency-check-" + name).start(() -> {
            try {
                result.complete(probe.getAsBoolean());
            } catch (Throwable e) {
                result.completeExceptionally(e);
            }
        });
        try {
            if (!result.get(TIMEOUT.toMillis(), TimeUnit.MILLISECONDS)) {
                throw new Error("startup dependency not ready, name=" + name);
            }
            LOGGER.info("startup dependency verified, name={}", name);
        } catch (TimeoutException e) {
            throw new Error("startup dependency check timed out, name=" + name + ", timeout=" + TIMEOUT, e);
        } catch (ExecutionException e) {
            throw new Error("startup dependency check failed, name=" + name, e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new Error("startup dependency check interrupted, name=" + name, e);
        }
    }

    private boolean pingPostgres() {
        var row = database.selectOne("SELECT 1 AS ok", PgStartupRow.class).orElse(null);
        return row != null && row.ok != null && row.ok == 1;
    }
}
