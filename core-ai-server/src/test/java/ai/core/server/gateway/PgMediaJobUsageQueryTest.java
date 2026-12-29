package ai.core.server.gateway;

import ai.core.server.testsupport.RecordingDatabase;
import org.junit.jupiter.api.Test;

import java.time.ZonedDateTime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Verifies placeholder parity and core-ng SQL inspector safety for {@link PgMediaJobUsageQuery}.
 *
 * @author xander
 */
class PgMediaJobUsageQueryTest {
    @Test
    void statementsBindEveryLiteralAndMatchPlaceholderCounts() {
        var database = new RecordingDatabase();
        var store = new PgMediaJobStore();
        store.database = database;
        var from = ZonedDateTime.parse("2026-12-20T00:00:00Z");
        var to = ZonedDateTime.parse("2026-12-27T00:00:00Z");

        store.usageTrend("u1", from, to, false);
        store.usageTrend("u1", from, to, true);
        store.modelUsage("u1", from, to);

        assertEquals(3, database.statementCount());
        assertTrue(database.statements().stream().noneMatch(sql -> sql.contains("'")));
        assertTrue(database.statements().stream().allMatch(sql -> sql.contains("completed_at IS NOT NULL")));
        assertTrue(database.statements().stream().allMatch(sql -> sql.contains("media_type IS NULL")));
        assertTrue(database.statements().stream().allMatch(sql -> sql.contains("IS DISTINCT FROM ?")));
    }
}
