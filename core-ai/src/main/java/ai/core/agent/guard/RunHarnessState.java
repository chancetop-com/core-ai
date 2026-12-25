package ai.core.agent.guard;

import ai.core.agent.ExecutionContext;
import ai.core.llm.domain.Usage;
import ai.core.tool.approval.AgentHarnessSnapshot;

import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiConsumer;

/**
 * @author Lim Chen
 */
public final class RunHarnessState {
    private static final String KEY = ExecutionContext.INTERNAL_VARIABLE_PREFIX + "run_harness_state";

    public static RunHarnessState attach(ExecutionContext context) {
        return attach(context, null);
    }

    public static RunHarnessState attach(ExecutionContext context, BiConsumer<String, Usage> graderUsage) {
        var state = new RunHarnessState(context, graderUsage);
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

    static void charge(ExecutionContext context, String source, String model, Usage usage) {
        if (usage == null) return;
        var budget = context.getRunBudget();
        if (budget != null) budget.recordExternalUsage(source, model, usage);
        var state = of(context);
        if (state != null && state.graderUsage != null) {
            state.graderUsage.accept(model, usage);
        } else if (context.getTokenCostCallback() != null) {
            context.getTokenCostCallback().accept(usage);
        }
    }

    private final ExecutionContext owner;
    private final BiConsumer<String, Usage> graderUsage;
    private volatile boolean assessing;
    private volatile GraderMode gradingMode;
    private volatile int iteration;
    private final RunEvidenceCollector evidenceCollector = new RunEvidenceCollector();
    private final RunStageTimings stageTimings = new RunStageTimings();
    private final AtomicInteger schemaRetryCount = new AtomicInteger();
    private volatile boolean decideFailClosed;
    private volatile boolean nativeResponseFormatDegraded;
    private volatile OutcomeGuardResult outcomeGuardResult;
    private final List<OutcomeGuardTraceEntry> outcomeGuardEvents = Collections.synchronizedList(new ArrayList<>());

    private RunHarnessState(ExecutionContext owner, BiConsumer<String, Usage> graderUsage) {
        this.owner = owner;
        this.graderUsage = graderUsage;
    }

    public RunEvidenceCollector evidenceCollector() {
        return evidenceCollector;
    }

    public RunStageTimings stageTimings() {
        return stageTimings;
    }

    public void beginAssessment() {
        assessing = true;
    }

    void grading(GraderMode mode, int attempt) {
        gradingMode = mode;
        iteration = attempt;
    }

    public void confirmAssessment() {
        if (!owner.isCancelled()) assessing = false;
    }

    Boolean schemaValid() {
        var latest = outcomeGuardResult;
        return latest == null ? null : latest.schemaValid();
    }

    public OutcomeGuardResult outcomeGuardResult() {
        var latest = outcomeGuardResult;
        if (assessing && latest != null && latest.status() == GuardStatus.SATISFIED) return null;
        return latest;
    }

    public OutcomeGuardResult terminalOutcome(boolean completed) {
        var latest = outcomeGuardResult;
        if (latest == null && gradingMode == null) return null;
        if (latest != null && (latest.status() == GuardStatus.GRADER_ERROR || latest.status() == GuardStatus.MAX_ITERATIONS_REACHED)) return latest;
        if (completed && !assessing) return latest;
        return new OutcomeGuardResult(GuardStatus.GRADER_ERROR, schemaValid(), nativeResponseFormatDegraded,
            latest != null && latest.evidenceTruncated(), Math.max(1, iteration), gradingMode,
            latest == null ? Map.of() : latest.probeScores(), latest == null ? List.of() : latest.failedCriteria(),
            false, "Outcome assessment interrupted");
    }

    void recordOutcome(OutcomeGuardResult result) {
        outcomeGuardResult = result;
    }

    void recordOutcomeEvent(OutcomeGuardTraceEntry event) {
        if (event != null) outcomeGuardEvents.add(event);
    }

    public List<OutcomeGuardTraceEntry> outcomeGuardEvents() {
        synchronized (outcomeGuardEvents) {
            return List.copyOf(outcomeGuardEvents);
        }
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

    public void restoreFrom(AgentHarnessSnapshot snapshot) {
        if (snapshot == null) return;
        evidenceCollector.restore(snapshot.originalQuery(), snapshot.evidenceRecords());
        stageTimings.restore(snapshot.stageLlmMs(), snapshot.stageMcpMs(),
                snapshot.stageDecisionMs(), snapshot.stageOutcomeGradeMs());
        schemaRetryCount.set(Math.max(0, snapshot.schemaRetryCount()));
        nativeResponseFormatDegraded = snapshot.nativeResponseFormatDegraded();
    }

    public record OutcomeGuardTraceEntry(int iteration, GuardStatus status, GraderMode graderMode,
                                         boolean llmFallbackTriggered, Boolean schemaValid, boolean evidenceTruncated,
                                         Map<String, Double> probeScores, List<String> failedCriteria,
                                         String feedbackMessage, boolean graderDegraded, String errorMessage,
                                         long durationMs, ZonedDateTime timestamp) {
        public OutcomeGuardTraceEntry {
            probeScores = probeScores == null ? Map.of() : Map.copyOf(probeScores);
            failedCriteria = failedCriteria == null ? List.of() : List.copyOf(failedCriteria);
        }
    }
}
