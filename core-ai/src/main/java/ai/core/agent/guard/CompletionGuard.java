package ai.core.agent.guard;

/**
 * @author Lim Chen
 */
@FunctionalInterface
public interface CompletionGuard {
    GuardVerdict evaluate(CompletionGuardContext context);

    default boolean requiresBufferedOutput() {
        return true;
    }
}
