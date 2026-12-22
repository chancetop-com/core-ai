package ai.core.agent.guard;

import java.util.Map;

/**
 * @author Lim Chen
 */
public final class JsonSchemaCompletionGuard implements CompletionGuard {
    private final JsonSchemaValidator validator;
    private final int maxSchemaRetries;

    public JsonSchemaCompletionGuard(String schema) {
        this(schema, 2);
    }

    public JsonSchemaCompletionGuard(String schema, int maxSchemaRetries) {
        if (maxSchemaRetries < 0) throw new IllegalArgumentException("maxSchemaRetries must not be negative");
        this.validator = new JsonSchemaValidator(schema);
        this.maxSchemaRetries = maxSchemaRetries;
    }

    @Override
    public GuardVerdict evaluate(CompletionGuardContext context) {
        var state = RunHarnessState.of(context.executionContext());
        if (state == null) state = RunHarnessState.attach(context.executionContext());
        var result = validator.validate(context.candidateOutput(), state.nativeResponseFormatDegraded());
        int attempt = state.schemaRetryCount() + 1;
        var status = GuardStatus.SATISFIED;
        if (!result.valid()) {
            if (attempt <= maxSchemaRetries && canRevise(context)) {
                state.recordSchemaRetry();
                status = GuardStatus.NEEDS_REVISION;
            } else {
                status = GuardStatus.MAX_ITERATIONS_REACHED;
            }
        }
        state.recordOutcome(new OutcomeGuardResult(status, result.valid(), state.nativeResponseFormatDegraded(),
            false, attempt, null, Map.of(), result.errors(), false, null));
        if (result.valid()) {
            return new GuardVerdict(status, null, Map.of("normalized_output", result.normalizedOutput()));
        }
        return new GuardVerdict(status, "Return only corrected JSON. " + String.join("; ", result.errors()), Map.of());
    }

    private boolean canRevise(CompletionGuardContext context) {
        return context.remainingTurns() > 0 && context.canInject().getAsBoolean()
            && (context.runBudget() == null || !context.runBudget().isHardLimitReached());
    }
}
