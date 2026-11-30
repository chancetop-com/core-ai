package ai.core.server.util;

import core.framework.db.UncheckedSQLException;

/**
 * Classifies the only error an insert may ignore: the row already exists from an earlier attempt.
 * Any other insert failure means the schema or data is wrong and must surface.
 *
 * @author stephen
 */
public final class MigrationErrors {
    private static final String PG_UNIQUE_VIOLATION = "23505";

    public static boolean isDuplicateKey(RuntimeException e) {
        return e instanceof UncheckedSQLException sql && PG_UNIQUE_VIOLATION.equals(sql.sqlSate);
    }

    private MigrationErrors() {
    }
}
