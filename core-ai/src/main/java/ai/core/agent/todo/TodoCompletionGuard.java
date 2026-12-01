package ai.core.agent.todo;

import ai.core.agent.Agent;
import ai.core.agent.ExecutionContext;
import ai.core.agent.NodeStatus;
import ai.core.decision.DecisionAnswer;
import ai.core.decision.DecisionOptions;
import ai.core.decision.DecisionProvider;
import ai.core.decision.DecisionRequest;
import ai.core.decision.DecisionResponse;
import ai.core.decision.DecisionUsage;
import ai.core.llm.domain.Message;
import ai.core.llm.domain.RoleType;
import ai.core.llm.domain.Usage;
import ai.core.telemetry.Tracer;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanKind;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.function.BooleanSupplier;

/**
 * Evaluates whether an agent ending its turn loop with unfinished todos forgot to update/complete them
 * or intentionally stopped to wait for user input, using a System One {@link DecisionProvider}.
 *
 * @author stephen
 */
public final class TodoCompletionGuard {
    private static final Logger LOGGER = LoggerFactory.getLogger(TodoCompletionGuard.class);
    private static final String SPAN_NAME = "agent.todo_completion_decision";
    private static final double DEFERRED_SUPPRESS_THRESHOLD = 0.50;
    private static final int MIN_REMAINING_TURNS_FOR_NUDGE = 2;

    private static final AttributeKey<Long> ATTR_TODO_TOTAL = AttributeKey.longKey("todo.total_count");
    private static final AttributeKey<Long> ATTR_TODO_INCOMPLETE = AttributeKey.longKey("todo.incomplete_count");
    private static final AttributeKey<Boolean> ATTR_TODO_UPDATED_IN_TURN = AttributeKey.booleanKey("todo.updated_in_turn");
    private static final AttributeKey<String> ATTR_DECISION_MODEL = AttributeKey.stringKey("decision.model");
    private static final AttributeKey<String> ATTR_DECISION_CHOICE = AttributeKey.stringKey("decision.choice");
    private static final AttributeKey<Double> ATTR_NUDGE_PROBABILITY = AttributeKey.doubleKey("decision.nudge_probability");
    private static final AttributeKey<Double> ATTR_DECISION_CONFIDENCE = AttributeKey.doubleKey("decision.confidence");
    private static final AttributeKey<String> ATTR_GUARD_OUTCOME = AttributeKey.stringKey("todo.guard.outcome");
    private static final AttributeKey<String> ATTR_SEVERITY = AttributeKey.stringKey("tool.result.severity");

    public static LoopState newLoopState() {
        return new LoopState();
    }

    private static double probabilityOf(DecisionAnswer answer, String label) {
        if (answer.probabilities() != null && answer.probabilities().containsKey(label)) {
            var value = answer.probabilities().get(label);
            return value != null && Double.isFinite(value) ? value : 0.0;
        }
        if (label.equals(answer.choice()) && answer.probability() != null && Double.isFinite(answer.probability())) {
            return answer.probability();
        }
        return 0.0;
    }

    private static String extractFinalAssistantText(List<Message> messages) {
        if (messages == null || messages.isEmpty()) return null;
        var last = messages.getLast();
        if (last.role != RoleType.ASSISTANT) return null;
        if (last.toolCalls != null && !last.toolCalls.isEmpty()) return null;
        var text = last.getJoinedTextContent();
        return text == null || text.isBlank() ? null : text;
    }

    private static boolean hasActiveBackgroundWork(ExecutionContext context) {
        var taskManager = context.getTaskManager();
        if (taskManager != null && taskManager.hasRunningTasks()) {
            return true;
        }
        var asyncManager = context.getAsyncTaskManager();
        return asyncManager != null && asyncManager.hasOpenTaskForSession(context.getSessionId());
    }

    private static boolean hasBudgetHeadroom(ExecutionContext context, int remainingTurns) {
        if (remainingTurns < MIN_REMAINING_TURNS_FOR_NUDGE) return false;
        var budget = context.getRunBudget();
        if (budget == null) return true;
        if (budget.isHardLimitReached()) return false;
        return budget.time() == null || budget.time().remainingMillis() > 5_000L;
    }

    private static void recordBudgetUsage(ExecutionContext context, String model, DecisionUsage usage) {
        var budget = context.getRunBudget();
        if (budget == null || usage == null) return;
        var llmUsage = new Usage();
        llmUsage.setPromptTokens(Math.max(0, usage.inputTokens()));
        llmUsage.setCompletionTokens(Math.max(0, usage.outputTokens()));
        llmUsage.setTotalTokens(llmUsage.getPromptTokens() + llmUsage.getCompletionTokens());
        budget.recordExternalUsage("todo-completion-decision", model, llmUsage);
    }

    private final TodoCompletionGuardConfig config;

    public TodoCompletionGuard(TodoCompletionGuardConfig config) {
        this.config = config == null ? TodoCompletionGuardConfig.defaultConfig() : config;
    }

    public TodoCompletionGuardConfig config() {
        return config;
    }

    public boolean shouldContinue(Agent agent, Tracer tracer, LoopState loopState,
                                  int remainingTurns, BooleanSupplier canInject) {
        if (!config.enabled() || loopState.nudgeCount >= config.maxNudgesPerRun()) return false;
        var context = agent.getExecutionContext();
        if (!passesPreflight(agent, context, remainingTurns)) return false;

        var tracker = TodoStateTracker.of(context);
        if (tracker == null || tracker.hadDirectReturnInCurrentRun()) return false;

        var assistantText = extractFinalAssistantText(agent.getMessages());
        if (assistantText == null) return false;

        var snapshot = tracker.resolve(context, agent.getMessages());
        if (snapshot == null || !snapshot.hasIncomplete() || tracker.isSuppressed(snapshot.fingerprint())) {
            return false;
        }
        if (loopState.nudgeCount > 0 && snapshot.fingerprint().equals(loopState.lastNudgedFingerprint)) {
            return false;
        }

        var provider = context.getDecisionProvider();
        if (provider == null || !provider.isAvailable()) return false;

        var invocation = new GuardInvocation(agent, context, tracer, tracker, snapshot, assistantText, loopState, canInject);
        return evaluateAndMaybeNudge(provider, invocation);
    }

    private boolean passesPreflight(Agent agent, ExecutionContext context, int remainingTurns) {
        if (!TodoCompletionGuardConfig.isRuntimeEnabled(context)) return false;
        if (context.isSubagent() || agent.getParentNode() != null) return false;
        if (agent.isCancelled() || agent.getNodeStatus() == NodeStatus.WAITING_FOR_USER_INPUT) return false;
        if (!hasBudgetHeadroom(context, remainingTurns)) return false;
        return !hasActiveBackgroundWork(context);
    }

    @SuppressWarnings("try")
    private boolean evaluateAndMaybeNudge(DecisionProvider provider, GuardInvocation inv) {
        var span = startSpan(inv.tracer(), inv.snapshot());
        try (var ignored = span.makeCurrent()) {
            var response = invokeDecision(provider, inv.snapshot(), inv.agent().getMessages(), inv.assistantText());
            if (response == null) {
                span.setAttribute(ATTR_GUARD_OUTCOME, "ERROR_FALLBACK");
                span.setAttribute(ATTR_SEVERITY, "WARN");
                return false;
            }
            recordBudgetUsage(inv.context(), response.model(), response.usage());
            return applyVerdict(inv, response, span);
        } finally {
            span.end();
        }
    }

    private DecisionResponse invokeDecision(DecisionProvider provider, TodoSnapshot snapshot,
                                            List<Message> messages, String assistantText) {
        var stateJson = TodoCompletionPrompts.buildStateJson(snapshot, messages, assistantText);
        var question = TodoCompletionPrompts.buildQuestion(snapshot.source());
        var request = new DecisionRequest(config.decisionModel(), stateJson, List.of(question));
        var options = new DecisionOptions(config.decisionTimeout(), TodoCompletionGuardConfig.DEFAULT_CONNECT_TIMEOUT);
        try {
            return provider.decide(request, options);
        } catch (RuntimeException e) {
            LOGGER.warn("todo completion decision check failed, falling back to normal turn end: {}", e.getMessage());
            return null;
        }
    }

    private boolean applyVerdict(GuardInvocation inv, DecisionResponse response, Span span) {
        var answer = response.answers().get(TodoCompletionPrompts.QUESTION_NAME);
        if (answer == null) {
            span.setAttribute(ATTR_GUARD_OUTCOME, "MISSING_ANSWER");
            return false;
        }
        double pForgot = probabilityOf(answer, TodoCompletionPrompts.LABEL_FORGOT);
        double pPremature = probabilityOf(answer, TodoCompletionPrompts.LABEL_PREMATURE);
        double pNudge = pForgot + pPremature;
        populateSpanDecision(span, response.model(), answer, pNudge);

        if (pNudge < config.nudgeThreshold()) {
            if (TodoCompletionPrompts.LABEL_DEFERRED.equals(answer.choice())
                    || probabilityOf(answer, TodoCompletionPrompts.LABEL_DEFERRED) >= DEFERRED_SUPPRESS_THRESHOLD) {
                inv.tracker().suppress(inv.snapshot().fingerprint());
                span.setAttribute(ATTR_GUARD_OUTCOME, "SUPPRESS_DEFERRED");
            } else {
                span.setAttribute(ATTR_GUARD_OUTCOME, "ALLOW_STOP");
            }
            return false;
        }
        if (inv.canInject() != null && !inv.canInject().getAsBoolean()) {
            span.setAttribute(ATTR_GUARD_OUTCOME, "SKIPPED_STATE_CHANGED");
            return false;
        }
        var winningLabel = pForgot >= pPremature
                ? TodoCompletionPrompts.LABEL_FORGOT : TodoCompletionPrompts.LABEL_PREMATURE;
        inv.loopState().nudgeCount++;
        inv.loopState().lastNudgedFingerprint = inv.snapshot().fingerprint();
        inv.agent().injectUserMessage(TodoCompletionPrompts.buildReminderMessage(inv.snapshot(), winningLabel));
        span.setAttribute(ATTR_GUARD_OUTCOME,
                TodoCompletionPrompts.LABEL_FORGOT.equals(winningLabel) ? "NUDGE_UPDATE" : "NUDGE_CONTINUE");
        LOGGER.info("todo completion guard injected reminder, sessionId={}, verdict={}, nudgeProb={}",
                inv.context().getSessionId(), winningLabel, pNudge);
        return true;
    }

    private Span startSpan(Tracer tracer, TodoSnapshot snapshot) {
        if (tracer == null || !tracer.isEnabled()) return Span.getInvalid();
        return tracer.getTracer().spanBuilder(SPAN_NAME)
                .setSpanKind(SpanKind.CLIENT)
                .setAttribute(ATTR_TODO_TOTAL, (long) snapshot.items().size())
                .setAttribute(ATTR_TODO_INCOMPLETE, (long) snapshot.incompleteCount())
                .setAttribute(ATTR_TODO_UPDATED_IN_TURN, snapshot.updatedInCurrentRun())
                .startSpan();
    }

    private void populateSpanDecision(Span span, String model, DecisionAnswer answer, double pNudge) {
        if (model != null) span.setAttribute(ATTR_DECISION_MODEL, model);
        if (answer.choice() != null) span.setAttribute(ATTR_DECISION_CHOICE, answer.choice());
        span.setAttribute(ATTR_NUDGE_PROBABILITY, pNudge);
        if (answer.confidence() != null && Double.isFinite(answer.confidence())) {
            span.setAttribute(ATTR_DECISION_CONFIDENCE, answer.confidence());
        }
    }

    public static final class LoopState {
        int nudgeCount;
        String lastNudgedFingerprint;

        private LoopState() {
        }
    }

    private record GuardInvocation(
            Agent agent,
            ExecutionContext context,
            Tracer tracer,
            TodoStateTracker tracker,
            TodoSnapshot snapshot,
            String assistantText,
            LoopState loopState,
            BooleanSupplier canInject) {
    }
}
