package ai.core.server;

import core.framework.db.Database;
import org.junit.jupiter.api.Test;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class StartupDependencyCheckTest {
    @Test
    void verifyPassesWhenPostgresResponds() {
        var database = mock(Database.class);
        var row = new PgStartupRow();
        row.ok = 1;
        when(database.selectOne(any(), any())).thenReturn(Optional.of(row));

        assertDoesNotThrow(() -> new StartupDependencyCheck(database).verify());
    }

    @Test
    void verifyFailsWhenPostgresIsUnavailable() {
        var database = mock(Database.class);
        when(database.selectOne(any(), any())).thenThrow(new RuntimeException("pg down"));

        assertThrows(Error.class, () -> new StartupDependencyCheck(database).verify());
    }

    @Test
    void verifyFailsWhenPostgresReturnsNoRow() {
        var database = mock(Database.class);
        when(database.selectOne(any(), any())).thenReturn(Optional.empty());

        assertThrows(Error.class, () -> new StartupDependencyCheck(database).verify());
    }

    @Test
    void verifyFailsWithoutAConfiguredStore() {
        assertThrows(Error.class, () -> new StartupDependencyCheck(null).verify());
    }
}
