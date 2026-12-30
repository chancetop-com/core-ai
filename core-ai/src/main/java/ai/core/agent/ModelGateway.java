package ai.core.agent;

import ai.core.agent.budget.BudgetCall;
import ai.core.agent.guard.RunHarnessState;
import ai.core.agent.internal.AgentHelper;
import ai.core.llm.domain.Choice;
import ai.core.llm.domain.CompletionRequest;
import ai.core.llm.domain.CompletionResponse;
import ai.core.llm.domain.Message;
import ai.core.llm.domain.Tool;
import ai.core.media.LegacyImageMigration;
import ai.core.media.SessionMediaContext;

import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;

/**
 * @author stephen
 */
final class ModelGateway {
    private static final int MAX_CONTEXT_RECOVERIES = 2;

    static Choice handLLM(Agent agent, List<Message> messages, List<Tool> tools) {
        var effectiveModel = resolveEffectiveModel(agent);
        // Some explicitly configured multimodal main models do not accept reasoning_effort.
        var reasoningEffort = effectiveModel != null && effectiveModel.equals(agent.multiModalModel) ? null : agent.reasoningEffort;
        var reqTools = AgentHelper.filterRedundantVisionTools(tools, agent.getExecutionContext().isVisionNative(), effectiveModel);
        var context = agent.getExecutionContext();
        var mediaStore = SessionMediaContext.store(context);
        var mediaKey = SessionMediaContext.key(context);
        // one-time migration of snapshots written before images became refs; an inline image that is
        // already in the working list would otherwise keep pinning its bytes for the whole session
        if (mediaStore != null && mediaKey != null) {
            LegacyImageMigration.migrate(messages, mediaStore, mediaKey);
        }
        var req = CompletionRequest.of(new CompletionRequest.CompletionRequestOptions(messages, reqTools, resolveTemperature(agent), effectiveModel, agent.getName(), null, agent.responseFormat, reasoningEffort));
        req.setSessionId(context.getSessionId());
        // an agent that captions images keeps them out of its requests, also those stored before it did
        req.setMediaStore(context.isVisionNative() ? mediaStore : null);
        req.setMediaKey(mediaKey);
        agent.lastLLMSpanContext = null;
        return aroundLLM(agent, r -> ResponseFormatFallbackHandler.invoke(agent, r), req);
    }

    static String resolveEffectiveModel(Agent agent) {
        // Image understanding is delegated through caption_image when the main model is text-only.
        // The main agent loop must never be silently transferred to multiModalModel by message history.
        return agent.model;
    }

    static Double resolveTemperature(Agent agent) {
        if (agent.getTemperature() != null) {
            return agent.getTemperature();
        }
        if (agent.llmProvider.config == null) return 0.0;
        return agent.llmProvider.config.getTemperature();
    }

    static Choice aroundLLM(Agent agent, Function<CompletionRequest, CompletionResponse> func, CompletionRequest request) {
        agent.agentLifecycles.forEach(alc -> alc.beforeModel(request, agent.getExecutionContext()));
        var resp = callWithContextRecovery(agent, func, request);

        for (var lifecycle : agent.agentLifecycles) {
            var retryMessages = lifecycle.onModelResponse(request, resp, agent.getExecutionContext());
            if (retryMessages != null && !retryMessages.isEmpty()) {
                retryMessages.forEach(agent::addMessage);
                resp = callWithContextRecovery(agent, func, request);
                break;
            }
        }

        return resp.choices.getFirst();
    }

    /**
     * A provider that rejects a request for exceeding its context window has emitted no output, so the
     * lifecycle may shrink the messages and the call can be safely repeated. Other failures propagate.
     */
    private static CompletionResponse callWithContextRecovery(Agent agent, Function<CompletionRequest, CompletionResponse> func,
                                                              CompletionRequest request) {
        for (int recoveries = 0; ; recoveries++) {
            try {
                return callLLM(agent, func, request);
            } catch (RuntimeException e) {
                if (recoveries >= MAX_CONTEXT_RECOVERIES) {
                    throw e;
                }
                boolean adjusted = false;
                for (var lifecycle : agent.agentLifecycles) {
                    if (lifecycle.onModelError(request, e, agent.getExecutionContext())) {
                        adjusted = true;
                        break;
                    }
                }
                if (!adjusted) {
                    throw e;
                }
            }
        }
    }

    static CompletionResponse callLLM(Agent agent, Function<CompletionRequest, CompletionResponse> func, CompletionRequest request) {
        var budget = agent.getExecutionContext().getRunBudget();
        if (budget != null && budget.time() != null && budget.time().remainingMillis() <= 0) {
            var token = agent.getExecutionContext().getCancellationToken();
            if (token != null) token.cancel(CancelReason.BUDGET_LIMITED);
            throw new CancellationException(CancelReason.BUDGET_LIMITED);
        }
        BudgetCall budgetCall = null;
        if (budget != null && budget.needsModelAdmission()) {
            var model = request.model != null ? request.model : agent.getModel();
            budgetCall = budget.admitModel(request, model);
        }
        if (budgetCall != null && !budgetCall.allowed()) {
            var token = agent.getExecutionContext().getCancellationToken();
            if (token != null) token.cancel(CancelReason.BUDGET_LIMITED);
            throw new CancellationException(CancelReason.BUDGET_LIMITED);
        }
        long started = System.nanoTime();
        try {
            var resp = func.apply(request);
            // Main-loop cost was previously ignored; addLlmUsage keeps token and estimated cost in one place.
            if (agent.getLLMProvider().chargesPerToken()) {
                agent.addLlmUsage(request.model != null ? request.model : agent.getModel(), resp.usage);
            } else {
                agent.addTokenCost(resp.usage);
            }
            if (budgetCall != null) budget.settleModel(budgetCall, request, resp);
            agent.agentLifecycles.forEach(alc -> alc.afterModel(request, resp, agent.getExecutionContext()));
            if (budgetCall != null && budget.isHardLimitReached()) {
                var token = agent.getExecutionContext().getCancellationToken();
                if (token != null) token.cancel(CancelReason.BUDGET_LIMITED);
            }
            return resp;
        } catch (RuntimeException e) {
            if (budgetCall != null && !budgetCall.settled()) budget.release(budgetCall);
            throw e;
        } finally {
            var state = RunHarnessState.of(agent.getExecutionContext());
            if (state != null) state.stageTimings().addLlmMs(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started));
        }
    }

    private ModelGateway() {
    }
}
