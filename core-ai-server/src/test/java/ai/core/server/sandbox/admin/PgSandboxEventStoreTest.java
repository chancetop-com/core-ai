package ai.core.server.sandbox.admin;

import core.framework.db.Database;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.ZonedDateTime;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Verifies PgSandboxEventStore SQL complies with core-ng prepared-statement validation (no single quotes).
 *
 * @author xander
 */
class PgSandboxEventStoreTest {
    @Test
    void queriesNeverEmbedSingleQuotesInSql() {
        var db = mock(Database.class);
        when(db.select(any(), eq(PgSandboxEventRow.class), any(Object[].class))).thenReturn(List.of());
        when(db.selectOne(any(), eq(PgSandboxEventCountRow.class), any(Object[].class))).thenReturn(Optional.empty());
        var store = new PgSandboxEventStore();
        store.database = db;

        store.latestFailureBySandboxIds(List.of("sb-1", "sb-2"));
        var query = new SandboxEventQuery("oom", null, null, null, null, "CONTAINER_OOM_KILLED,SUBPROCESS_OOM_KILLED",
                null, true, ZonedDateTime.now().minusHours(24), 50, 0);
        store.query(query);
        store.count(query);

        var sqlCaptor = ArgumentCaptor.forClass(String.class);
        verify(db, times(2)).select(sqlCaptor.capture(), eq(PgSandboxEventRow.class), any(Object[].class));
        for (var sql : sqlCaptor.getAllValues()) {
            assertFalse(sql.contains("'"), "SQL must not contain single quotes: " + sql);
        }

        var countSqlCaptor = ArgumentCaptor.forClass(String.class);
        verify(db).selectOne(countSqlCaptor.capture(), eq(PgSandboxEventCountRow.class), any(Object[].class));
        assertFalse(countSqlCaptor.getValue().contains("'"), "Count SQL must not contain single quotes");
    }
}
