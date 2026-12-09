package ai.core.server.async;

import core.framework.db.Database;
import core.framework.inject.Inject;

import java.util.function.BooleanSupplier;

/**
 * PostgreSQL transaction runner backed by {@link Database#beginTransaction()}.
 *
 * @author xander
 */
public class PgAsyncTransactionRunner implements AsyncTransactionRunner {
    @Inject
    public Database database;

    @Override
    public boolean runInTransaction(BooleanSupplier work) {
        try (var transaction = database.beginTransaction()) {
            if (work.getAsBoolean()) {
                transaction.commit();
                return true;
            }
            transaction.rollback();
            return false;
        }
    }
}
