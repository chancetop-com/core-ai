package ai.core.server;

/**
 * The size of the main pool as it is created at startup. Bound as a bean so the trace connection budget check
 * compares against the pool that really exists, not against the configured value that the server's
 * max_connections may have clamped (see {@link DbPoolBudget}).
 *
 * @author stephen
 */
public class MainDbPool {
    public final int min;
    public final int max;

    public MainDbPool(int min, int max) {
        this.min = min;
        this.max = max;
    }
}
