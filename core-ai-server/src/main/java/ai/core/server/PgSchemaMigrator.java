package ai.core.server;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.configuration.FluentConfiguration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Applies pending Flyway migrations from the classpath when the server starts, so a deployed image always runs
 * against the schema it expects. The main database keeps its schema history in {@code app}; a dedicated trace
 * database keeps it in {@code public}.
 *
 * @author stephen
 */
public final class PgSchemaMigrator {
    private static final Logger LOGGER = LoggerFactory.getLogger(PgSchemaMigrator.class);
    static final String MIGRATION_LOCATION = "classpath:db/migration";
    static final String MAIN_SCHEMA = "app";
    static final String TRACE_SCHEMA = "public";

    public static void migrateMain(String url, String user, String password) {
        migrate("main", configuration(url, user, password, MAIN_SCHEMA), MAIN_SCHEMA);
    }

    public static void migrateTrace(String url, String user, String password) {
        migrate("trace", configuration(url, user, password, TRACE_SCHEMA), TRACE_SCHEMA);
    }

    static FluentConfiguration configuration(String url, String user, String password, String defaultSchema) {
        return Flyway.configure()
            .dataSource(url, user, password)
            .locations(MIGRATION_LOCATION)
            .defaultSchema(defaultSchema);
    }

    private static void migrate(String target, FluentConfiguration configuration, String defaultSchema) {
        var result = configuration.load().migrate();
        LOGGER.info("postgres migration completed, target={}, schema={}, migrationsExecuted={}, initialVersion={}, targetVersion={}",
            target, defaultSchema, result.migrationsExecuted, result.initialSchemaVersion, result.targetSchemaVersion);
    }

    private PgSchemaMigrator() {
    }
}
