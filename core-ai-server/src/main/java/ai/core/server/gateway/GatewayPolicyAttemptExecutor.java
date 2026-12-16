package ai.core.server.gateway;

import ai.core.api.server.gateway.GatewayRoutingConstants;
import ai.core.llm.domain.CompletionRequest;
import ai.core.llm.domain.CompletionResponse;
import ai.core.llm.streaming.StreamingCallback;
import ai.core.server.domain.GatewayRoutingPolicyConfig;
import core.framework.web.exception.BadRequestException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;

import static ai.core.server.gateway.GatewaySupport.hasText;

/**
 * Executes policy-planned attempt chains for {@link GatewayLLMProvider} with pre-output failover
 * and plane-scoped cross-pool overflow controls.
 *
 * @author stephen
 */
final class GatewayPolicyAttemptExecutor {
    private static final Logger LOGGER = LoggerFactory.getLogger(GatewayPolicyAttemptExecutor.class);

    private final GatewayRoutingEngine routingEngine;
    private final GatewayModelFailover failover;
    private final GatewayOverflowCircuitBreaker overflowCircuitBreaker;
    private volatile GatewayTrafficAlertService alertService;

    GatewayPolicyAttemptExecutor(GatewayRoutingEngine routingEngine, GatewayModelFailover failover,
                                 GatewayOverflowCircuitBreaker overflowCircuitBreaker,
                                 GatewayTrafficAlertService alertService) {
        this.routingEngine = routingEngine;
        this.failover = failover;
        this.overflowCircuitBreaker = overflowCircuitBreaker;
        this.alertService = alertService;
    }

    /** Replaces the alert collaborator once the notification pipeline is bound. */
    void configureAlerts(GatewayTrafficAlertService alerts) {
        if (alerts != null) this.alertService = alerts;
    }

    CompletionResponse execute(GatewayLLMProvider provider, CompletionRequest request, StreamingCallback callback,
                               String endpoint, GatewayTrafficPlane plane) {
        var lease = plane == GatewayTrafficPlane.EXTERNAL ? overflowCircuitBreaker.acquireLease() : null;
        try {
            return executeWithLease(provider, request, callback, endpoint, plane, lease);
        } finally {
            overflowCircuitBreaker.releaseLease(lease);
        }
    }

    private CompletionResponse executeWithLease(GatewayLLMProvider provider, CompletionRequest request,
                                                StreamingCallback callback, String endpoint,
                                                GatewayTrafficPlane plane,
                                                GatewayOverflowCircuitBreaker.OverflowLease lease) {
        var overflowAllowed = lease != null && lease.allowed();
        var resolved = resolvePolicyPlan(request.model, endpoint, plane, overflowAllowed);
        var plan = resolved.plan();
        var candidates = filterSupportedCandidates(plan.orderedAttempts(), request);
        var settings = policySettings(plane);
        var attemptEndpoint = resolved.responses() ? GatewayModelService.ENDPOINT_RESPONSES : endpoint;
        var state = new ExecutionState(provider, candidates, settings, plane, plan.overflowReason(), plan.primaryPools(),
                attemptEndpoint, lease);
        var snapshot = candidates.size() > 1 ? GatewayModelFailover.RequestSnapshot.capture(request) : null;
        var originalModel = request.model;
        var originalEndpoint = request.getEndpoint();

        int index = 0;
        String failureReason = null;
        while (index < candidates.size()) {
            var tracking = snapshot == null ? null : new GatewayModelFailover.OutputTrackingCallback(callback, request.isPassthrough());
            var attemptCallback = tracking == null ? callback : tracking;
            try {
                if (snapshot != null) snapshot.restore(request);
                return invokeCandidate(request, attemptCallback, state, index, failureReason);
            } catch (RuntimeException e) {
                var outcome = handleFailure(state, index, e, callback, tracking, failureReason);
                if (outcome.nextIndex() < 0) throw e;
                index = outcome.nextIndex();
                failureReason = outcome.crossPoolReason();
            } finally {
                request.model = originalModel;
                request.setEndpoint(originalEndpoint);
            }
        }
        throw new IllegalStateException("gateway policy failover exhausted every attempt without a result");
    }

    private CompletionResponse invokeCandidate(CompletionRequest request, StreamingCallback attemptCallback,
                                               ExecutionState state, int index, String failureReason) {
        var attempt = state.candidates().get(index);
        LOGGER.debug("gateway attempt executing, plane={}, pool={}, provider={}, model={}, upstream={}, stage={}, crossPoolOverflow={}, attempt={}/{}",
                state.plane().wireName(), attempt.pool(), attempt.provider().name, attempt.modelId(), attempt.upstreamModel(),
                attempt.stage(), attempt.crossPoolOverflow(), index + 1, state.candidates().size());
        var routing = GatewayRoutingTrace.of(state.plane(), attempt, state.primaryPools(), state.overflowReason(), failureReason);
        var target = new GatewayLLMProvider.AttemptTarget(attempt.provider(), attempt.upstreamModel(),
                attempt.modelConfig(), attempt.modelId(), state.attemptEndpoint(), routing);
        var response = state.provider().executeAttempt(request, attemptCallback, target);
        failover.recordSuccess(GatewayModelFailover.providerKey(attempt.provider()), attempt.modelId());
        if (state.plane() == GatewayTrafficPlane.EXTERNAL && attempt.crossPoolOverflow()) {
            overflowCircuitBreaker.recordOverflowSuccess(state.lease());
            LOGGER.info("gateway cross-pool attempt succeeded, plane={}, pool={}, provider={}, model={}, stage={}, crossPoolOverflow=true, overflowReason={}",
                    state.plane().wireName(), attempt.pool(), attempt.provider().name, attempt.modelId(), attempt.stage(), routing.fallbackReason());
            alertService.onOverflowServed(state.plane(), attempt, routing.fallbackReason());
        }
        return response;
    }

    private FailureOutcome handleFailure(ExecutionState state, int index, RuntimeException error,
                                         StreamingCallback callback, GatewayModelFailover.OutputTrackingCallback tracking,
                                         String previousReason) {
        var attempt = state.candidates().get(index);
        var classification = GatewayUpstreamErrorClassifier.classify(error, state.settings().quotaKeywords());
        if (classification.shouldRecordCooldown()) {
            failover.recordFailure(GatewayModelFailover.providerKey(attempt.provider()), attempt.modelId(), classification.isQuota());
        }
        if (state.plane() == GatewayTrafficPlane.EXTERNAL && attempt.crossPoolOverflow() && classification.isQuota()
                && overflowCircuitBreaker.recordOverflowQuotaFailure(state.lease(), state.settings().policy())) {
            var snapshot = overflowCircuitBreaker.snapshot(state.settings().policy());
            alertService.onBreakerOpened(snapshot.consecutiveQuotaFailures(), snapshot.openMinutes());
        }
        if (classification.isAuthError()) {
            // a rejected credential is not a capacity problem, so no candidate switch follows; the operator
            // still has to know which provider to repair
            alertService.onAuthError(state.plane(), attempt, classification.statusCode(), state.attemptEndpoint());
        }
        if (tracking != null && tracking.outputEmitted() || callback.isCancelled()) return new FailureOutcome(-1, null);
        var nextIndex = GatewayUpstreamErrorClassifier.nextEligibleAttemptIndex(
                state.candidates(), index, classification, state.settings().overflowTrigger(), state.plane());
        if (nextIndex < 0) return new FailureOutcome(-1, null);
        var next = state.candidates().get(nextIndex);
        var crossPoolReason = GatewayUpstreamErrorClassifier.nextOverflowReason(next, classification, previousReason);
        LOGGER.warn("gateway attempt failed before producing output, switching candidate, plane={}, fromPool={}, toPool={}, "
                        + "model={}, toModel={}, fromStage={}, toStage={}, crossPoolOverflow={}, attempt={}/{}, endpoint={}, reason={}, error={}",
                state.plane().wireName(), attempt.pool(), next.pool(), attempt.modelId(), next.modelId(),
                attempt.stage(), next.stage(), next.crossPoolOverflow(), index + 1, state.candidates().size(),
                state.attemptEndpoint(), crossPoolReason, error.getMessage());
        return new FailureOutcome(nextIndex, crossPoolReason);
    }

    private PolicySettings policySettings(GatewayTrafficPlane plane) {
        var policy = routingEngine.currentPolicy();
        var rule = routingEngine.planeRule(policy, plane);
        var quotaKeywords = policy != null && policy.quotaErrorKeywords != null && !policy.quotaErrorKeywords.isEmpty()
                ? policy.quotaErrorKeywords
                : GatewayRoutingPolicyService.DEFAULT_QUOTA_ERROR_KEYWORDS;
        var overflowTrigger = rule != null && hasText(rule.overflowTrigger)
                ? rule.overflowTrigger
                : GatewayRoutingConstants.OVERFLOW_TRIGGER_QUOTA_ONLY;
        return new PolicySettings(policy, quotaKeywords, overflowTrigger);
    }

    private ResolvedPolicyPlan resolvePolicyPlan(String model, String endpoint, GatewayTrafficPlane plane, boolean overflowAllowed) {
        if (GatewayModelService.ENDPOINT_RESPONSES.equals(endpoint)) {
            var plan = routingEngine.planAttempts(model, GatewayEndpointType.RESPONSES, plane,
                    failover::isUnhealthy, failover::isQuotaCooledDown, overflowAllowed);
            return new ResolvedPolicyPlan(plan, true);
        }
        try {
            var plan = routingEngine.planAttempts(model, GatewayEndpointType.CHAT_COMPLETIONS, plane,
                    failover::isUnhealthy, failover::isQuotaCooledDown, overflowAllowed);
            return new ResolvedPolicyPlan(plan, false);
        } catch (BadRequestException e) {
            var responsesPlan = planResponsesOrNull(model, plane, overflowAllowed);
            if (responsesPlan != null) return new ResolvedPolicyPlan(responsesPlan, true);
            throw e;
        }
    }

    private GatewayAttemptPlan planResponsesOrNull(String model, GatewayTrafficPlane plane, boolean overflowAllowed) {
        try {
            return routingEngine.planAttempts(model, GatewayEndpointType.RESPONSES, plane,
                    failover::isUnhealthy, failover::isQuotaCooledDown, overflowAllowed);
        } catch (BadRequestException e) {
            LOGGER.debug("responses endpoint fallback plan unavailable, model={}, plane={}, reason={}",
                    model, plane.wireName(), e.getMessage());
            return null;
        }
    }

    private List<PlannedAttempt> filterSupportedCandidates(List<PlannedAttempt> ordered, CompletionRequest request) {
        var filtered = new ArrayList<PlannedAttempt>(ordered.size());
        for (var candidate : ordered) {
            if (candidate.stage() == AttemptStage.PRIMARY_POOL || candidate.stage() == AttemptStage.MISSING_MODEL_DIRECT
                    || candidate.stage() == AttemptStage.LEGACY
                    || GatewayModelFailover.supportsRequest(candidate.modelConfig(), request)) {
                filtered.add(candidate);
            }
        }
        return filtered.isEmpty() ? ordered : filtered;
    }

    private record ExecutionState(GatewayLLMProvider provider, List<PlannedAttempt> candidates, PolicySettings settings,
                                  GatewayTrafficPlane plane, String overflowReason, List<String> primaryPools,
                                  String attemptEndpoint, GatewayOverflowCircuitBreaker.OverflowLease lease) {
    }

    private record FailureOutcome(int nextIndex, String crossPoolReason) {
    }

    private record ResolvedPolicyPlan(GatewayAttemptPlan plan, boolean responses) {
    }

    private record PolicySettings(GatewayRoutingPolicyConfig policy, List<String> quotaKeywords, String overflowTrigger) {
    }
}
