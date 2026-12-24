package ai.core.agent.guard;

import ai.core.agent.ExecutionContext;
import ai.core.agent.budget.RunBudget;
import ai.core.telemetry.Tracer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.ZonedDateTime;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.TimeUnit;

/**
 * @author Lim Chen
 */
public final class OutcomeRubricGuard implements CompletionGuard {
    private static final Logger LOGGER = LoggerFactory.getLogger(OutcomeRubricGuard.class);

    static boolean exhausted(ExecutionContext context, RunBudget budget) {
        return context.isCancelled() || budget != null && (budget.isHardLimitReached()
            || budget.time() != null && budget.time().isExpired()
            || budget.tokens() != null && budget.tokens().remainingOutputTokens() == 0);
    }

    static RunBudget checkBudget(ExecutionContext context) {
        var budget = context.getRunBudget();
        if (exhausted(context, budget)) throw new IllegalStateException("Grading budget exhausted or run cancelled");
        return budget;
    }

    private final OutcomeRubricGuardConfig config;
    private final OutcomeGrader grader;
    private final Tracer tracer;

    public OutcomeRubricGuard(OutcomeRubricGuardConfig config) {
        this(config, new TieredOutcomeGrader(config));
    }

    public OutcomeRubricGuard(OutcomeRubricGuardConfig config, OutcomeGrader grader) {
        this(config, grader, null);
    }

    public OutcomeRubricGuard(OutcomeRubricGuardConfig config, OutcomeGrader grader, Tracer tracer) {
        this.config = Objects.requireNonNull(config);
        this.grader = Objects.requireNonNull(grader);
        this.tracer = tracer;
    }

    @Override
    public GuardVerdict evaluate(CompletionGuardContext context) {
        var state = RunHarnessState.of(context.executionContext());
        if (state == null) state = RunHarnessState.attach(context.executionContext());
        state.grading(config.graderMode(), context.iterationIndex());
        long start = System.nanoTime();
        var span = OutcomeGuardTracer.start(tracer);
        try (var _ = span.makeCurrent()) {
            var grade = grade(context);
            var result = result(context, state, grade);
            state.recordOutcome(result);
            long elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
            state.stageTimings().addOutcomeGradeMs(elapsed);
            OutcomeGuardTracer.finish(span, config, result, grade.llmFallbackTriggered(), elapsed);
            String feedback = null;
            if (result.status() == GuardStatus.NEEDS_REVISION) {
                feedback = grade.feedbackMessage();
                if (feedback == null || feedback.isBlank()) feedback = "Revise the answer to satisfy the rubric: " + String.join(", ", result.failedCriteria());
            }
            state.recordOutcomeEvent(new RunHarnessState.OutcomeGuardTraceEntry(
                result.iterationsUsed(), result.status(), result.graderMode(), grade.llmFallbackTriggered(),
                result.schemaValid(), result.evidenceTruncated(), result.probeScores(), result.failedCriteria(),
                feedback, result.graderDegraded(), result.errorMessage(), elapsed, ZonedDateTime.now()));
            return new GuardVerdict(result.status(), feedback, Map.of());
        } finally {
            span.end();
        }
    }

    private GradingResult grade(CompletionGuardContext context) {
        if (context.iterationIndex() > config.maxIterations() || exhausted(context.executionContext(), context.runBudget())) {
            return new GradingResult(GuardStatus.MAX_ITERATIONS_REACHED, null, false, Map.of(), context.priorFailedCriteria(),
                null, config.graderMode(), false, false, "Grading limit reached or cancelled");
        }
        var input = new GradingInput(context.taskInput(), context.candidateOutput(), context.runToolResults(),
            config.rubric(), config.probes(), config.responseSchema(), config.requiredEvidenceTools(),
            context.priorFailedCriteria(), context.iterationIndex(), context.executionContext());
        try {
            return Objects.requireNonNull(grader.grade(input));
        } catch (RuntimeException e) {
            return new GradingResult(GuardStatus.GRADER_ERROR, null, false, Map.of(), List.of(),
                null, config.graderMode(), false, false, "Outcome grader unavailable or invalid response");
        }
    }

    private OutcomeGuardResult result(CompletionGuardContext context, RunHarnessState state, GradingResult grade) {
        var status = grade.status();
        boolean degraded = grade.graderDegraded();
        boolean stopped = exhausted(context.executionContext(), context.runBudget());
        if (status == GuardStatus.SATISFIED && stopped) status = GuardStatus.GRADER_ERROR;
        if (status == GuardStatus.GRADER_ERROR && !stopped && config.onGraderError() == OnGraderError.FAIL_OPEN) {
            LOGGER.warn("outcome grader unavailable, policy=FAIL_OPEN, iteration={}", context.iterationIndex());
            status = GuardStatus.SATISFIED;
            degraded = true;
        }
        if (status == GuardStatus.NEEDS_REVISION && (context.iterationIndex() >= config.maxIterations()
            || stopped || context.remainingTurns() <= 0 || !context.canInject().getAsBoolean())) {
            status = GuardStatus.MAX_ITERATIONS_REACHED;
        }
        var schemaValid = grade.schemaValid();
        if (schemaValid == null) schemaValid = state.schemaValid();
        return new OutcomeGuardResult(status, schemaValid, state.nativeResponseFormatDegraded(), grade.evidenceTruncated(),
            context.iterationIndex(), config.graderMode(), grade.probeScores(), grade.failedCriteria(), degraded, grade.errorMessage());
    }
}
