package ai.core.server.agent;

import ai.core.server.domain.DefinitionType;
import core.framework.db.Database;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Verifies agent name query SQL complies with core-ng prepared-statement validation.
 *
 * @author stephen
 */
class PgAgentDefinitionStoreSqlTest {
    @Test
    void nameQuerySqlHasNoLiterals() {
        var db = mock(Database.class);
        when(db.select(anyString(), eq(PgAgentDefinitionRow.class), any(Object[].class))).thenReturn(List.of());
        var store = new PgAgentDefinitionStore();
        store.database = db;

        store.findByCanonicalNameKey("agent-name", DefinitionType.AGENT);
        store.findNameConflicts("agent-name", "exclude-id", true, null);
        store.findNameConflicts("agent-name", null, false, "owner-id");

        var sql = ArgumentCaptor.forClass(String.class);
        verify(db, atLeastOnce()).select(sql.capture(), eq(PgAgentDefinitionRow.class), any(Object[].class));
        for (var statement : sql.getAllValues()) {
            assertFalse(statement.contains("'"), "SQL must not contain single quotes: " + statement);
        }
    }
}
