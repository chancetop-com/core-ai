package ai.core.server;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * @author stephen
 */
class PgSchemaMigratorTest {
    private static final String URL = "jdbc:postgresql://localhost:5432/core_ai";

    @Test
    void mainDatabaseKeepsHistoryInAppSchema() {
        var configuration = PgSchemaMigrator.configuration(URL, "core_ai", "core_ai", PgSchemaMigrator.MAIN_SCHEMA);

        assertEquals("app", configuration.getDefaultSchema());
        assertEquals("classpath:db/migration", configuration.getLocations()[0].getDescriptor());
        assertFalse(configuration.isOutOfOrder());
        assertTrue(configuration.isValidateOnMigrate());
        assertNotNull(configuration.getDataSource());
    }

    @Test
    void traceDatabaseKeepsHistoryInPublicSchema() {
        var configuration = PgSchemaMigrator.configuration(URL, "core_ai", "core_ai", PgSchemaMigrator.TRACE_SCHEMA);

        assertEquals("public", configuration.getDefaultSchema());
    }

    @Test
    void migrationsArePackagedOnTheClasspath() {
        var classLoader = Thread.currentThread().getContextClassLoader();

        assertNotNull(classLoader.getResource("db/migration/V1__dataset.sql"));
        assertNotNull(classLoader.getResource("db/migration/V76__skill_namespace_transfer.sql"));
        assertNotNull(classLoader.getResource("db/migration/V78__file_record_short_id.sql"));
        assertNotNull(classLoader.getResource("db/migration/V79__headless_agent_harness.sql"));
    }
}
