package ai.core.server.approval;

import core.framework.db.Database;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.ZonedDateTime;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * core-ng QueryInspector rejects any SQL string containing a single quote or a wildcard at runtime, so cleanup
 * statements must bind JSON empty literals and enum names through placeholders.
 *
 * @author Stephen
 */
class PgToolApprovalCheckpointSqlTest {
    @Test
    void cleanupStatementsUsePlaceholdersInsteadOfStringLiterals() {
        var database = mock(Database.class);
        when(database.execute(anyString(), any(Object[].class))).thenReturn(0);
        var dao = new PgToolApprovalCheckpointDao(database);
        var now = ZonedDateTime.now();

        dao.cleanupTerminalCheckpoints(now);
        dao.cleanupExpiredTokens(now);

        var sqlCaptor = ArgumentCaptor.forClass(String.class);
        verify(database, times(2)).execute(sqlCaptor.capture(), any(Object[].class));
        for (var sql : sqlCaptor.getAllValues()) {
            assertFalse(sql.contains("'"), sql);
            assertFalse(sql.contains("= '{}'"), sql);
        }
        assertTrue(sqlCaptor.getAllValues().getFirst().contains("agent_persistence_json = ?"));
        assertTrue(sqlCaptor.getAllValues().getFirst().contains("a.status = ?"));
    }
}
