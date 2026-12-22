package ai.core.agent;

import ai.core.agent.guard.CompletionGuard;
import ai.core.agent.guard.CompletionGuardContext;
import ai.core.agent.guard.GuardStatus;
import ai.core.agent.guard.RunHarnessState;
import ai.core.agent.internal.AgentHelper;
import ai.core.agent.todo.TodoCompletionGuard;
import ai.core.llm.domain.Message;
import ai.core.llm.domain.RoleType;
import ai.core.session.GuardedStreamingCallback;

import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

/**
 * @author Lim Chen
 */
final class AgentCompletionGuardRunner {
    private final Agent agent;
    private final ExecutionContext context;
    private final RunHarnessState state;
    private final boolean guarded;
    private final Map<CompletionGuard, Integer> iterations = new IdentityHashMap<>();
    private final Map<CompletionGuard, List<String>> failedCriteria = new IdentityHashMap<>();
    private final StringBuilder output = new StringBuilder();
    private Runnable disarm;
    private boolean accepted;
    private boolean stopped;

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

    void beginTurn(int turn) {
        context.getCustomVariables().put(AgentHarnessOptions.TURN_INDEX, guarded ? turn : 0);
    }

    boolean afterTurn(List<Message> messages, int remaining) {
        if (Boolean.TRUE.equals(context.getCustomVariable(AgentHarnessOptions.DECISION_FAILURE))) {
            throw new IllegalStateException("DECIDE_FAIL_CLOSED: decision unavailable");
        }
        if (!guarded) appendLegacyText(messages);
        if (agent.isCancelled()) return false;
        if (AgentHelper.lastIsToolMsg(agent.getMessages()) || PendingUserInputInjector.hasPending(agent)) return true;
        var last = messages.getLast();
        if (guarded && (last.role != RoleType.ASSISTANT || last.toolCalls != null && !last.toolCalls.isEmpty())) return true;
        String candidate = Objects.requireNonNullElse(last.getJoinedTextContent(), "");
        if (guarded && last.reasoningContent != null && candidate.startsWith("<think>" + last.reasoningContent + "</think>\n")) {
            candidate = candidate.substring(last.reasoningContent.length() + "<think></think>\n".length());
        }
        return evaluate(candidate, remaining);
    }

    private void appendLegacyText(List<Message> messages) {
        var text = messages.stream().filter(m -> m.role == RoleType.ASSISTANT).map(Message::getTextContent).collect(Collectors.joining(""));
        if (text.isEmpty()) return;
        if (!output.isEmpty()) output.append("\n\n");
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
