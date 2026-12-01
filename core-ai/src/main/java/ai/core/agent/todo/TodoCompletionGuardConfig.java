package ai.core.agent.todo;

import ai.core.agent.ExecutionContext;

import java.time.Duration;
import java.util.function.BooleanSupplier;

/**
 * Configuration for {@link TodoCompletionGuard}, which uses a System One decision model at the end of a
 * turn loop to check whether an agent with unfinished todos forgot to update/finish them or intentionally
 * paused to wait for user input.
 *
 * @author stephen
 */
public record TodoCompletionGuardConfig(
        boolean enabled,
        String decisionModel,
        double nudgeThreshold,
        int maxNudgesPerRun,
        Duration decisionTimeout) {
    public static final String SYS_PROP_ENABLED = "agent.todo.completion-guard.enabled";
    public static final String ENV_ENABLED = "CORE_AI_TODO_COMPLETION_GUARD";
    public static final String CONTEXT_ENABLED_SUPPLIER_KEY = ExecutionContext.INTERNAL_VARIABLE_PREFIX + "todoGuardEnabledSupplier";
    public static final double DEFAULT_NUDGE_THRESHOLD = 0.65;
    public static final int DEFAULT_MAX_NUDGES_PER_RUN = 1;
    public static final Duration DEFAULT_DECISION_TIMEOUT = Duration.ofSeconds(5);
    public static final Duration DEFAULT_CONNECT_TIMEOUT = Duration.ofSeconds(2);

    private static volatile BooleanSupplier runtimeEnabledSupplier;

    public static TodoCompletionGuardConfig defaultConfig() {
        return new TodoCompletionGuardConfig(true, null, DEFAULT_NUDGE_THRESHOLD,
                DEFAULT_MAX_NUDGES_PER_RUN, DEFAULT_DECISION_TIMEOUT);
    }

    public static TodoCompletionGuardConfig disabled() {
        return new TodoCompletionGuardConfig(false, null, DEFAULT_NUDGE_THRESHOLD,
                DEFAULT_MAX_NUDGES_PER_RUN, DEFAULT_DECISION_TIMEOUT);
    }

    public static void configureRuntimeEnabled(BooleanSupplier supplier) {
        runtimeEnabledSupplier = supplier;
    }

    public static boolean isRuntimeEnabled(ExecutionContext context) {
        var prop = System.getProperty(SYS_PROP_ENABLED);
        if (prop != null && !prop.isBlank()) {
            return Boolean.parseBoolean(prop.trim());
        }
        var env = System.getenv(ENV_ENABLED);
        if (env != null && !env.isBlank()) {
            return Boolean.parseBoolean(env.trim());
        }
        if (context != null) {
            var supplier = context.getCustomVariable(CONTEXT_ENABLED_SUPPLIER_KEY);
            if (supplier instanceof BooleanSupplier booleanSupplier) {
                return booleanSupplier.getAsBoolean();
            }
        }
        var globalSupplier = runtimeEnabledSupplier;
        return globalSupplier == null || globalSupplier.getAsBoolean();
    }

    public TodoCompletionGuardConfig {
        if (nudgeThreshold <= 0.0 || nudgeThreshold > 1.0 || Double.isNaN(nudgeThreshold)) {
            throw new IllegalArgumentException("nudgeThreshold must be in (0.0, 1.0]: " + nudgeThreshold);
        }
        if (maxNudgesPerRun < 0) {
            throw new IllegalArgumentException("maxNudgesPerRun must be >= 0: " + maxNudgesPerRun);
        }
        if (decisionTimeout == null || decisionTimeout.isZero() || decisionTimeout.isNegative()) {
            throw new IllegalArgumentException("decisionTimeout must be positive");
        }
    }
}
