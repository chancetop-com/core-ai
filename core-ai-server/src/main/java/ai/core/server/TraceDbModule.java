package ai.core.server;

import ai.core.server.trace.PgCrossPoolOverflowRow;
import ai.core.server.trace.PgLastOverflowRow;
import ai.core.server.trace.PgLlmModelMetricsRow;
import ai.core.server.trace.PgLlmThroughputRow;
import ai.core.server.trace.PgMigrationProgressRow;
import ai.core.server.trace.PgSpanMigrationLockRow;
import ai.core.server.trace.PgSpanMigrationMarkerRow;
import ai.core.server.trace.PgSpanRow;
import ai.core.server.trace.PgSpanTokenTotalsRow;
import ai.core.server.trace.PgTraceAggregateRow;
import ai.core.server.trace.PgTraceCountRow;
import ai.core.server.trace.PgTraceDailyUsageRow;
import ai.core.server.trace.PgTraceDimensionTrendRow;
import ai.core.server.trace.PgTraceFacetRow;
import ai.core.server.trace.PgTraceIdRow;
import ai.core.server.trace.PgTraceRollupRow;
import ai.core.server.trace.PgTraceRow;
import ai.core.server.trace.PgTraceStatsRow;
import ai.core.server.trace.PgTraceTraceIdRow;
import ai.core.server.trace.PgTraceTrendRow;
import ai.core.server.trace.service.PgTracePayloadRow;
import ai.core.server.trace.service.PgTraceStorageKeyRow;
import core.framework.db.Database;
import core.framework.module.DBConfig;
import core.framework.module.Module;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Duration;
import java.util.List;

/**
 * Binds the named trace datasource. Trace tables get their own pool even when they share the main
 * database, so a blocked trace query cannot exhaust the connections that serve the rest of the API.
 * Setting {@code sys.trace.db.url} points the same stores at a dedicated PostgreSQL.
 *
 * <p>Must be loaded right after {@link PostgresModule}: the trace stores are created when their store
 * modules bind them, and eager injection would fail without the named bean.
 *
 * <p>core-ng keeps the transaction connection in a static ThreadLocal, so a transaction on one datasource
 * must never call the other. No trace code opens a main-database transaction.
 *
 * @author stephen
 */
public class TraceDbModule extends Module {
    public static final String NAME = "trace";
    private static final Logger LOGGER = LoggerFactory.getLogger(TraceDbModule.class);

    /**
     * Every view the trace stores select into, in one place. core-ng only validates a view class when it is
     * registered, and an unregistered one fails the query instead of the startup, so the list is asserted
     * against the row classes on the classpath by {@code TraceDbViewRegistrationTest}.
     */
    static List<Class<?>> views() {
        return List.of(
            PgStartupRow.class,
            PgSettingRow.class,
            PgSpanRow.class,
            PgSpanTokenTotalsRow.class,
            PgTraceCountRow.class,
            PgTraceIdRow.class,
            PgLlmThroughputRow.class,
            PgLlmModelMetricsRow.class,
            PgSpanMigrationLockRow.class,
            PgSpanMigrationMarkerRow.class,
            PgMigrationProgressRow.class,
            PgTraceRow.class,
            PgTraceFacetRow.class,
            PgTraceAggregateRow.class,
            PgTraceTraceIdRow.class,
            PgTraceRollupRow.class,
            PgTraceStatsRow.class,
            PgTraceTrendRow.class,
            PgTraceDimensionTrendRow.class,
            PgTraceDailyUsageRow.class,
            PgTracePayloadRow.class,
            PgTraceStorageKeyRow.class,
            PgCrossPoolOverflowRow.class,
            PgLastOverflowRow.class);
    }

    @Override
    protected void initialize() {
        if (!booleanProperty("sys.trace.db.enabled", true)) {
            // rollback lever: keep the code path unchanged but share the main pool again
            registerViews(db());
            bind(Database.class, NAME, bean(Database.class));
            LOGGER.info("trace datasource disabled, trace stores share the main datasource");
            return;
        }

        var url = property("sys.trace.db.url").orElse("");
        var dedicated = !url.isBlank();
        var config = db(NAME);
        config.url(dedicated ? url : requiredProperty("sys.db.url"));
        var user = property("sys.trace.db.user").orElse("");
        var resolvedUser = user.isBlank() ? requiredProperty("sys.db.user") : user;
        config.user(resolvedUser);
        var password = property("sys.trace.db.password").orElse("");
        var resolvedPassword = password.isBlank() ? requiredProperty("sys.db.password") : password;
        config.password(resolvedPassword);
        var poolMin = intProperty("sys.trace.db.pool.min", 1);
        var poolMax = intProperty("sys.trace.db.pool.max", 4);
        var timeoutSeconds = intProperty("sys.trace.db.timeout.seconds", 10);
        config.poolSize(poolMin, poolMax);
        config.timeout(Duration.ofSeconds(timeoutSeconds));
        registerViews(config);
        LOGGER.info("trace datasource configured, dedicated={}, pool={}..{}, timeout={}s",
            dedicated, poolMin, poolMax, timeoutSeconds);

        var check = new TraceDbCheck(booleanProperty("sys.trace.db.schema.check", true),
            plannedConnections(dedicated, poolMax),
            dedicated ? plannedMainConnections() : 0,
            booleanProperty("sys.trace.db.conn.budget.fail", false));
        bind(check);
        if (dedicated) {
            onStartup(() -> PgSchemaMigrator.migrateTrace(url, resolvedUser, resolvedPassword));
        }
        onStartup(check::verify);
    }

    private int plannedConnections(boolean dedicated, int tracePoolMax) {
        var replicas = intProperty("sys.trace.db.conn.budget.replicas", 2);
        var reserve = intProperty("sys.trace.db.conn.budget.reserve", 10);
        if (dedicated) return tracePoolMax * replicas + reserve;
        return plannedMainConnections() + tracePoolMax * replicas;
    }

    // the main pool draws on its own database when the trace database is dedicated, so it needs its own budget
    private int plannedMainConnections() {
        var replicas = intProperty("sys.trace.db.conn.budget.replicas", 2);
        var reserve = intProperty("sys.trace.db.conn.budget.reserve", 10);
        return mainPoolMax() * replicas + reserve;
    }

    // the pool PostgresModule really creates: it clamps the configured max to the server's connection budget
    private int mainPoolMax() {
        return bean(MainDbPool.class).max;
    }

    private void registerViews(DBConfig config) {
        for (var view : views()) {
            config.view(view);
        }
    }

    private int intProperty(String key, int defaultValue) {
        var value = property(key).orElse(null);
        if (value == null || value.isBlank()) return defaultValue;
        try {
            return Integer.parseInt(value.strip());
        } catch (NumberFormatException e) {
            LOGGER.warn("invalid int property {}, using {}", key, defaultValue);
            return defaultValue;
        }
    }

    private boolean booleanProperty(String key, boolean defaultValue) {
        var value = property(key).orElse(null);
        if (value == null || value.isBlank()) return defaultValue;
        return Boolean.parseBoolean(value.strip());
    }
}
