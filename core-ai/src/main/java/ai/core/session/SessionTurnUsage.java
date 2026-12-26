package ai.core.session;

import ai.core.agent.Agent;
import ai.core.agent.budget.CostBudget;
import ai.core.api.server.session.TurnCompleteEvent;
import ai.core.session.transcript.TranscriptUsage;

/**
 * Builds turn-complete usage deltas, including cancelled turns. Keeping this in
 * one place ensures budget cancels report the same token/cost figures as normal
 * completions.
 *
 * @author stephen
 */
public final class SessionTurnUsage {
    public static Before before(Agent agent) {
        var usage = agent.getCurrentTokenUsage();
        var details = usage.getPromptTokensDetails();
        return new Before(usage.getPromptTokens(), usage.getCompletionTokens(), agent.getCurrentCostUsd(),
                details != null ? details.cachedTokens : 0, usage.getCacheCreationTokens());
    }

    public static TurnCompleteEvent cancelled(Agent agent, String sessionId, String output, Before before) {
        var event = TurnCompleteEvent.cancelled(sessionId, output);
        populate(agent, event, before);
        return event;
    }

    public static TranscriptUsage of(Agent agent, Before before) {
        var usageAfter = agent.getCurrentTokenUsage();
        var details = usageAfter.getPromptTokensDetails();
        var cached = details == null ? 0 : details.cachedTokens - before.cached;
        return new TranscriptUsage(
            usageAfter.getPromptTokens() - before.input,
            usageAfter.getCompletionTokens() - before.output,
            cached,
            agent.getCurrentCostUsd() - before.cost);
    }

    public static void populate(Agent agent, TurnCompleteEvent event, Before before) {
        var usageAfter = agent.getCurrentTokenUsage();
        event.inputTokens = usageAfter.getPromptTokens() - before.input;
        event.outputTokens = usageAfter.getCompletionTokens() - before.output;
        var detailsAfter = usageAfter.getPromptTokensDetails();
        event.cachedTokens = detailsAfter != null ? detailsAfter.cachedTokens - before.cached : null;
        long cacheCreationAfter = usageAfter.getCacheCreationTokens();
        event.cacheCreationTokens = cacheCreationAfter > 0 || before.cacheCreation > 0
                ? cacheCreationAfter - before.cacheCreation : null;
        event.costUsd = agent.getCurrentCostUsd() - before.cost;
        var budget = agent.getExecutionContext().getRunBudget();
        if (budget == null) return;
        event.budgetExhausted = budget.isHardLimitReached();
        event.budgetLevel = budget.level().name();
        event.budgetBinding = budget.binding() == null ? null : budget.binding().name();
        event.budgetTokensSpent = budget.tokens() == null ? null : budget.tokens().spentTokens();
        event.budgetCostSpent = budget.cost() == null ? null
                : budget.cost().spentMicros() / (double) CostBudget.MICROS_PER_USD;
        event.budgetCostEstimated = budget.cost() == null ? null : budget.costEstimateMissing();
    }

    private SessionTurnUsage() {
    }

    public record Before(long input, long output, double cost, long cached, long cacheCreation) {
    }
}
