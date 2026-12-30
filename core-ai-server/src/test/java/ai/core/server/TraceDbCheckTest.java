package ai.core.server;

import core.framework.db.Database;
import org.junit.jupiter.api.Test;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * @author stephen
 */
class TraceDbCheckTest {
    private final Database database = mock(Database.class);
    private final Database mainDatabase = mock(Database.class);

    @Test
    void passesWhenSchemaAndBudgetFit() {
        when(database.selectOne("SELECT 1 AS ok", PgStartupRow.class)).thenReturn(Optional.of(ok()));
        when(database.selectOne(contains("app."), eq(PgStartupRow.class))).thenReturn(Optional.of(ok()));
        when(database.selectOne(contains("current_setting"), eq(PgSettingRow.class), eq("max_connections")))
            .thenReturn(Optional.of(setting("100")));

        var check = check(true, 100, 0, false);

        assertDoesNotThrow(check::verify);
    }

    @Test
    void failsFastWhenTraceTableIsMissing() {
        when(database.selectOne("SELECT 1 AS ok", PgStartupRow.class)).thenReturn(Optional.of(ok()));
        when(database.selectOne(contains("app.traces"), eq(PgStartupRow.class))).thenReturn(Optional.of(ok()));
        when(database.selectOne(contains("app.spans"), eq(PgStartupRow.class)))
            .thenThrow(new RuntimeException("relation does not exist"));
        when(database.selectOne(contains("current_setting"), eq(PgSettingRow.class), eq("max_connections")))
            .thenReturn(Optional.of(setting("300")));

        var check = check(true, 100, 0, false);

        var error = assertThrows(IllegalStateException.class, check::verify);
        assertTrue(error.getMessage().contains("app.spans"));
    }

    @Test
    void budgetOverrunOnlyWarnsByDefault() {
        when(database.selectOne("SELECT 1 AS ok", PgStartupRow.class)).thenReturn(Optional.of(ok()));
        when(database.selectOne(contains("current_setting"), eq(PgSettingRow.class), eq("max_connections")))
            .thenReturn(Optional.of(setting("100")));

        var check = check(false, 118, 0, false);

        assertDoesNotThrow(check::verify);
    }

    @Test
    void budgetOverrunFailsWhenConfigured() {
        when(database.selectOne("SELECT 1 AS ok", PgStartupRow.class)).thenReturn(Optional.of(ok()));
        when(database.selectOne(contains("current_setting"), eq(PgSettingRow.class), eq("max_connections")))
            .thenReturn(Optional.of(setting("100")));

        var check = check(false, 118, 0, true);

        var error = assertThrows(IllegalStateException.class, check::verify);
        assertTrue(error.getMessage().contains("connection budget"));
    }

    @Test
    void mainPoolBudgetOverrunOnlyWarnsWhenTraceDatabaseIsDedicated() {
        when(database.selectOne("SELECT 1 AS ok", PgStartupRow.class)).thenReturn(Optional.of(ok()));
        when(database.selectOne(contains("current_setting"), eq(PgSettingRow.class), eq("max_connections")))
            .thenReturn(Optional.of(setting("100")));
        when(mainDatabase.selectOne(contains("current_setting"), eq(PgSettingRow.class), eq("max_connections")))
            .thenReturn(Optional.of(setting("100")));

        var check = check(false, 18, 110, false);

        assertDoesNotThrow(check::verify);
    }

    @Test
    void mainPoolBudgetOverrunFailsWhenConfigured() {
        when(database.selectOne("SELECT 1 AS ok", PgStartupRow.class)).thenReturn(Optional.of(ok()));
        when(database.selectOne(contains("current_setting"), eq(PgSettingRow.class), eq("max_connections")))
            .thenReturn(Optional.of(setting("100")));
        when(mainDatabase.selectOne(contains("current_setting"), eq(PgSettingRow.class), eq("max_connections")))
            .thenReturn(Optional.of(setting("100")));

        var check = check(false, 18, 110, true);

        var error = assertThrows(IllegalStateException.class, check::verify);
        assertTrue(error.getMessage().contains("main connection budget"));
    }

    @Test
    void mainPoolIsNotCheckedWhenItSharesTheTraceDatabase() {
        when(database.selectOne("SELECT 1 AS ok", PgStartupRow.class)).thenReturn(Optional.of(ok()));
        when(database.selectOne(contains("current_setting"), eq(PgSettingRow.class), eq("max_connections")))
            .thenReturn(Optional.of(setting("100")));

        var check = check(false, 18, 0, false);

        assertDoesNotThrow(check::verify);
        verifyNoInteractions(mainDatabase);
    }

    private TraceDbCheck check(boolean schemaCheck, int planned, int plannedMain, boolean fail) {
        var check = new TraceDbCheck(schemaCheck, planned, plannedMain, fail);
        check.database = database;
        check.mainDatabase = mainDatabase;
        return check;
    }

    private PgStartupRow ok() {
        var row = new PgStartupRow();
        row.ok = 1;
        return row;
    }

    private PgSettingRow setting(String value) {
        var row = new PgSettingRow();
        row.value = value;
        return row;
    }
}

