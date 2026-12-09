package ai.core.server.async;

import java.util.function.BooleanSupplier;

/**
 * Executes a multi-table async state transition inside a single database transaction.
 *
 * @author xander
 */
public interface AsyncTransactionRunner {
    boolean runInTransaction(BooleanSupplier work);

    default void runInTransaction(Runnable work) {
        runInTransaction(() -> {
            work.run();
            return true;
        });
    }
}
