package ai.core.agent.guard;

import ai.core.agent.ExecutionContext;

import java.util.concurrent.atomic.AtomicInteger;

/**
 * @author Lim Chen
 */
public final class RunHarnessState {
    private static final String KEY = ExecutionContext.INTERNAL_VARIABLE_PREFIX + "run_harness_state";

    public static RunHarnessState attach(ExecutionContext context) {
        var state = new RunHarnessState(context);
        var variables = context.getCustomVariables();
        synchronized (variables) {
            variables.put(KEY, state);
        }
        return state;
    }

    public static RunHarnessState of(ExecutionContext context) {
        if (context == null) return null;
        var variables = context.getCustomVariables();
        synchronized (variables) {
            return variables.get(KEY) instanceof RunHarnessState state && state.owner.equals(context) ? state : null;
        }
    }

    public static boolean isDecideFailClosed(ExecutionContext context) {
        var state = of(context);
        return state != null && state.decideFailClosed;
    }

    private final ExecutionContext owner;
    private final RunEvidenceCollector evidenceCollector = new RunEvidenceCollector();
    private final RunStageTimings stageTimings = new RunStageTimings();
    private final AtomicInteger schemaRetryCount = new AtomicInteger();
    private volatile boolean decideFailClosed;
    private volatile boolean nativeResponseFormatDegraded;
    private volatile OutcomeGuardResult outcomeGuardResult;

    private RunHarnessState(ExecutionContext owner) {
        this.owner = owner;
    }

    public RunEvidenceCollector evidenceCollector() {
        return evidenceCollector;
    }

    public RunStageTimings stageTimings() {
        return stageTimings;
    }

    public OutcomeGuardResult outcomeGuardResult() {
        return outcomeGuardResult;
    }

    void recordOutcome(OutcomeGuardResult result) {
        outcomeGuardResult = result;
    }

    public void setDecideFailClosed(boolean value) {
        decideFailClosed = value;
    }

    public void markNativeResponseFormatDegraded() {
        nativeResponseFormatDegraded = true;
    }

    public boolean nativeResponseFormatDegraded() {
        return nativeResponseFormatDegraded;
    }

    public int schemaRetryCount() {
        return schemaRetryCount.get();
    }

    void recordSchemaRetry() {
        schemaRetryCount.incrementAndGet();
    }
}
