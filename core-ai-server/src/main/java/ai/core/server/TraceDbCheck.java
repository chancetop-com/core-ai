package ai.core.server;

import core.framework.db.Database;
import core.framework.inject.Inject;
import core.framework.inject.Named;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.OptionalInt;

/**
 * Fails startup when the trace datasource is unreachable or its schema is missing, instead of letting the
 * first trace write discover it. A dedicated trace database is migrated at startup, so an empty one means
 * the migration did not run or failed rather than a transient error.
 *
 * <p>The connection budget check runs on every startup: the main and trace pools are sized independently,
 * and their sum per replica must stay below the server's max_connections.
 *
 * @author stephen
 */
public class TraceDbCheck {
    private static final Logger LOGGER = LoggerFactory.getLogger(TraceDbCheck.class);
    private static final List<String> TRACE_TABLES = List.of(
        "app.traces",
        "app.spans",
        "app.trace_payloads",
        "app.trace_daily_stats",
        "app.analytics_daily_stats"
    );

    @Inject
    @Named(TraceDbModule.NAME)
    Database database;

    @Inject
    Database mainDatabase;

    private final boolean schemaCheck;
    private final int plannedConnections;
    private final int plannedMainConnections;
    private final boolean failOnBudgetExceeded;

    public TraceDbCheck(boolean schemaCheck, int plannedConnections, int plannedMainConnections, boolean failOnBudgetExceeded) {
        this.schemaCheck = schemaCheck;
        this.plannedConnections = plannedConnections;
        this.plannedMainConnections = plannedMainConnections;
        this.failOnBudgetExceeded = failOnBudgetExceeded;
    }

    public void verify() {
        verifyConnectivity();
        if (schemaCheck) verifySchema();
        verifyConnectionBudget("trace", database, plannedConnections);
        // a dedicated trace database is a second budget: the main pool is then checked against the main database
        if (plannedMainConnections > 0) verifyConnectionBudget("main", mainDatabase, plannedMainConnections);
    }

    private void verifyConnectivity() {
        PgStartupRow row;
        try {
            row = database.selectOne("SELECT 1 AS ok", PgStartupRow.class).orElse(null);
        } catch (RuntimeException e) {
            throw new IllegalStateException("trace database is not reachable, check sys.trace.db.url", e);
        }
        if (row == null || row.ok == null || row.ok != 1) {
            throw new IllegalStateException("trace database is not reachable");
        }
        LOGGER.info("trace database verified");
    }

    private void verifySchema() {
        for (var table : TRACE_TABLES) {
            try {
                database.selectOne("SELECT 1 AS ok FROM " + table + " WHERE false", PgStartupRow.class);
            } catch (RuntimeException e) {
                throw new IllegalStateException("trace database is missing " + table
                    + ", check the startup migration against sys.trace.db.url", e);
            }
        }
        LOGGER.info("trace database schema verified, tables={}", TRACE_TABLES.size());
    }

    private void verifyConnectionBudget(String pool, Database target, int planned) {
        var limit = maxConnections(pool, target);
        if (limit.isEmpty()) return;
        if (planned <= limit.getAsInt()) {
            LOGGER.info("{} connection budget verified, planned={}, maxConnections={}", pool, planned, limit.getAsInt());
            return;
        }
        var message = pool + " connection budget exceeded, planned=" + planned + ", maxConnections=" + limit.getAsInt();
        if (failOnBudgetExceeded) throw new IllegalStateException(message);
        LOGGER.warn(message);
    }

    private OptionalInt maxConnections(String pool, Database target) {
        String maxConnections;
        try {
            maxConnections = target.selectOne("SELECT current_setting(?) AS value", PgSettingRow.class, "max_connections")
                .map(row -> row.value)
                .orElse(null);
        } catch (RuntimeException e) {
            LOGGER.warn("{} max_connections is not available, connection budget check skipped, error={}", pool, e.getMessage());
            return OptionalInt.empty();
        }
        if (maxConnections == null || maxConnections.isBlank()) {
            LOGGER.warn("{} max_connections is not available, connection budget check skipped", pool);
            return OptionalInt.empty();
        }
        try {
            return OptionalInt.of(Integer.parseInt(maxConnections));
        } catch (NumberFormatException e) {
            LOGGER.warn("unexpected max_connections value, pool={}, value={}, connection budget check skipped", pool, maxConnections);
            return OptionalInt.empty();
        }
    }
}
