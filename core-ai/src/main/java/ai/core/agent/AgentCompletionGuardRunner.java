package ai.core.agent;

import ai.core.agent.guard.CompletionGuard;
import ai.core.agent.guard.CompletionGuardContext;
import ai.core.agent.guard.GuardStatus;
import ai.core.agent.guard.RunHarnessState;
import ai.core.agent.internal.AgentHelper;
import ai.core.agent.todo.TodoCompletionGuard;
import ai.core.agent.todo.TodoStateTracker;
import ai.core.llm.domain.Message;
import ai.core.llm.domain.RoleType;
import ai.core.session.GuardedStreamingCallback;
import ai.core.tool.approval.AgentHarnessSnapshot;

import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

/**
 * @author Lim Chen
 */
final class AgentCompletionGuardRunner {
    static AgentCompletionGuardRunner forResume(Agent agent, AgentHarnessSnapshot snapshot) {
        return new AgentCompletionGuardRunner(agent, snapshot);
    }

    private final Agent agent;
    private final ExecutionContext context;
    private final RunHarnessState state;
    private final boolean guarded;
    private final Map<CompletionGuard, Integer> iterations = new IdentityHashMap<>();
    private final Map<CompletionGuard, List<String>> failedCriteria = new IdentityHashMap<>();
    private final StringBuilder output = new StringBuilder();
    private final StringBuilder lengthContinuationBuffer = new StringBuilder();
    private Runnable disarm;
    private boolean accepted;
    private boolean stopped;
    private boolean previousTurnContinuedText;

    AgentCompletionGuardRunner(Agent agent, String query) {
        this.agent = agent;
        context = agent.getExecutionContext();
        state = RunHarnessState.attach(context, agent::addLlmUsage);
        state.evidenceCollector().beginRun(query);
        state.setDecideFailClosed(agent.harnessOptions.decideFailClosed());
        context.getCustomVariables().remove(AgentHarnessOptions.DECISION_FAILURE);
        guarded = agent.hasStructuredOrOutcomeGuard();
        if (guarded && !(agent.getStreamingCallback() instanceof GuardedStreamingCallback)) {
            agent.setStreamingCallback(new GuardedStreamingCallback(AgentHelper.elseDefaultCallback(agent.getStreamingCallback())));
        }
        TodoCompletionGuard.beginRun(context, agent.getTracer());
        if (agent.harnessOptions.budgetFactory() != null) {
            var budget = agent.harnessOptions.budgetFactory().get();
            context.setRunBudget(budget);
            if (budget != null) disarm = budget.arm(context.getCancellationToken());
        }
    }

    private AgentCompletionGuardRunner(Agent agent, AgentHarnessSnapshot snapshot) {
        this.agent = agent;
        context = agent.getExecutionContext();
        state = RunHarnessState.attach(context, agent::addLlmUsage);
        state.restoreFrom(snapshot);
        state.setDecideFailClosed(agent.harnessOptions.decideFailClosed());
        context.getCustomVariables().remove(AgentHarnessOptions.DECISION_FAILURE);
        guarded = agent.hasStructuredOrOutcomeGuard();
        if (guarded && !(agent.getStreamingCallback() instanceof GuardedStreamingCallback)) {
            agent.setStreamingCallback(new GuardedStreamingCallback(AgentHelper.elseDefaultCallback(agent.getStreamingCallback())));
        }
        if (snapshot != null && snapshot.accumulatedOutput() != null && !snapshot.accumulatedOutput().isEmpty()) {
            output.append(snapshot.accumulatedOutput());
        }
        restoreGuardMaps(snapshot);
        if (agent.harnessOptions.budgetFactory() != null) {
            var budget = agent.harnessOptions.budgetFactory().get();
            context.setRunBudget(budget);
            if (budget != null) disarm = budget.arm(context.getCancellationToken());
        }
    }

    private void restoreGuardMaps(AgentHarnessSnapshot snapshot) {
        if (snapshot == null) return;
        var guards = agent.getCompletionGuards();
        for (int i = 0; i < guards.size(); i++) {
            var guard = guards.get(i);
            var iter = snapshot.guardIterationsByIndex().get(i);
            if (iter != null) iterations.put(guard, iter);
            var failed = snapshot.failedCriteriaByIndex().get(i);
            if (failed != null) failedCriteria.put(guard, List.copyOf(failed));
        }
    }

    AgentHarnessSnapshot captureHarnessSnapshot(int turnsUsed, long activeElapsedMs) {
        var guards = agent.getCompletionGuards();
        var iterMap = new LinkedHashMap<Integer, Integer>();
        var failedMap = new LinkedHashMap<Integer, List<String>>();
        for (int i = 0; i < guards.size(); i++) {
            var guard = guards.get(i);
            var iter = iterations.get(guard);
            if (iter != null) iterMap.put(i, iter);
            var failed = failedCriteria.get(guard);
            if (failed != null) failedMap.put(i, List.copyOf(failed));
        }
        var tracker = TodoStateTracker.of(context);
        var todoSnapshot = tracker != null ? tracker.captureSnapshot() : null;
        var budget = context.getRunBudget();
        AgentHarnessSnapshot.BudgetUsageSnapshot budgetUsage = null;
        if (budget != null) {
            var tokens = budget.tokens();
            var cost = budget.cost();
            budgetUsage = new AgentHarnessSnapshot.BudgetUsageSnapshot(
                    activeElapsedMs,
                    tokens != null ? tokens.promptTokens() : 0L,
                    tokens != null ? tokens.completionTokens() : 0L,
                    tokens != null ? tokens.cachedTokens() : 0L,
                    cost != null ? cost.spentMicros() : 0L,
                    cost != null ? cost.mediaSpentMicros() : 0L
            );
        }
        var timings = state.stageTimings();
        return new AgentHarnessSnapshot(
                state.evidenceCollector().taskInput(),
                output.toString(),
                turnsUsed,
                activeElapsedMs,
                state.evidenceCollector().snapshot(),
                timings.llmMs(),
                timings.mcpMs(),
                timings.decisionMs(),
                timings.outcomeGradeMs(),
                state.schemaRetryCount(),
                state.nativeResponseFormatDegraded(),
                iterMap,
                failedMap,
                todoSnapshot,
                budgetUsage
        );
    }

    void beginTurn(int turn) {
        context.getCustomVariables().put(AgentHarnessOptions.TURN_INDEX, guarded ? turn : 0);
    }

    boolean afterTurn(List<Message> messages, int remaining) {
        return afterTurn(messages, remaining, false);
    }

    boolean afterTurn(List<Message> messages, int remaining, boolean continuingTruncatedText) {
        if (Boolean.TRUE.equals(context.getCustomVariable(AgentHarnessOptions.DECISION_FAILURE))) {
            throw new IllegalStateException("DECIDE_FAIL_CLOSED: decision unavailable");
        }
        if (!guarded) appendLegacyText(messages);
        if (agent.isCancelled()) return false;
        if (continuingTruncatedText) {
            if (guarded) appendGuardedContinuation(messages);
            previousTurnContinuedText = true;
            return true;
        }
        previousTurnContinuedText = false;
        if (AgentHelper.lastIsToolMsg(agent.getMessages()) || PendingUserInputInjector.hasPending(agent)) {
            lengthContinuationBuffer.setLength(0);
            return true;
        }
        var last = messages.getLast();
        if (guarded && (last.role != RoleType.ASSISTANT || last.toolCalls != null && !last.toolCalls.isEmpty())) return true;
        String candidate = extractGuardedCandidate(last);
        if (guarded && !lengthContinuationBuffer.isEmpty()) {
            candidate = lengthContinuationBuffer + candidate;
            lengthContinuationBuffer.setLength(0);
        }
        return evaluate(candidate, remaining);
    }

    void stopForLengthCap(List<Message> messages, boolean lengthCapReached) {
        if (Boolean.TRUE.equals(context.getCustomVariable(AgentHarnessOptions.DECISION_FAILURE))) {
            throw new IllegalStateException("DECIDE_FAIL_CLOSED: decision unavailable");
        }
        if (!guarded) appendLegacyText(messages);
        previousTurnContinuedText = false;
        lengthContinuationBuffer.setLength(0);
        if (lengthCapReached) stopped = true;
    }

    private void appendGuardedContinuation(List<Message> messages) {
        for (var message : messages) {
            if (message.role == RoleType.ASSISTANT) {
                lengthContinuationBuffer.append(extractGuardedCandidate(message));
            }
        }
    }

    private String extractGuardedCandidate(Message message) {
        String candidate = Objects.requireNonNullElse(message.getJoinedTextContent(), "");
        if (guarded && message.reasoningContent != null && candidate.startsWith("<think>" + message.reasoningContent + "</think>\n")) {
            return candidate.substring(message.reasoningContent.length() + "<think></think>\n".length());
        }
        return candidate;
    }

    private void appendLegacyText(List<Message> messages) {
        var text = messages.stream()
                .filter(m -> m.role == RoleType.ASSISTANT)
                .map(Message::getTextContent)
                .filter(Objects::nonNull)
                .collect(Collectors.joining(""));
        if (text.isEmpty()) return;
        if (!previousTurnContinuedText && !output.isEmpty()) output.append("\n\n");
        output.append(text);
    }

    private boolean evaluate(String candidate, int remaining) {
        state.beginAssessment();
        String current = candidate;
        for (var guard : agent.getCompletionGuards()) {
            var input = new CompletionGuardContext(agent, context, state.evidenceCollector().taskInput(), current,
                state.evidenceCollector().snapshot(), iterations.merge(guard, 1, Integer::sum),
                failedCriteria.getOrDefault(guard, List.of()), remaining, this::canInject, context.getRunBudget());
            var verdict = guard.evaluate(input);
            if (verdict.normalizedOutput() != null) current = verdict.normalizedOutput();
            if (verdict.status() == GuardStatus.NEEDS_REVISION) {
                if (state.outcomeGuardResult() != null) failedCriteria.put(guard, state.outcomeGuardResult().failedCriteria());
                if (canInject() && verdict.feedbackMessage() != null) agent.injectUserMessage(verdict.feedbackMessage());
                return true;
            }
            if (verdict.status() != GuardStatus.SATISFIED) {
                stopped = true;
                var result = state.outcomeGuardResult();
                if (result == null || !Boolean.FALSE.equals(result.schemaValid())) output.append(current);
                return false;
            }
        }
        if (PendingUserInputInjector.hasPending(agent)) return true;
        state.confirmAssessment();
        if (guarded && !agent.isCancelled()) output.append(current);
        accepted = true;
        return false;
    }

    private boolean canInject() {
        return !agent.isCancelled() && !PendingUserInputInjector.hasPending(agent);
    }

    String finish(int turns) {
        agent.applyRetentionBudget();
        var text = output.toString();
        agent.setOutput(text);
        if (agent.getNodeStatus() == NodeStatus.WAITING_FOR_USER_APPROVAL) {
            return text;
        }
        if (!stopped && !(guarded && accepted) && turns >= agent.maxTurnNumber) {
            agent.logger.warn("agent run out of turns: maxTurnNumber - {}", agent.maxTurnNumber);
            throw new MaxTurnsExceededException(agent.maxTurnNumber);
        }
        if (accepted && guarded && !agent.isCancelled() && agent.getStreamingCallback() instanceof GuardedStreamingCallback callback) {
            callback.release(text);
        }
        return text;
    }

    void close() {
        if (disarm != null) disarm.run();
    }
}
