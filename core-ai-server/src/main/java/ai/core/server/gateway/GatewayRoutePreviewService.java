package ai.core.server.gateway;

import ai.core.api.server.gateway.GatewayRoutePreviewAttemptView;
import ai.core.api.server.gateway.GatewayRoutePreviewRequest;
import ai.core.api.server.gateway.GatewayRoutePreviewView;
import ai.core.api.server.gateway.GatewayRoutingConstants;
import ai.core.server.user.UserStore;
import core.framework.inject.Inject;
import core.framework.web.exception.BadRequestException;

import java.util.ArrayList;
import java.util.List;

import static ai.core.server.gateway.GatewaySupport.trimToNull;

/**
 * Plans the attempt chain a plane would execute for one model and endpoint, without issuing any upstream
 * call. This is the operator's answer to "where would this request actually go", including cooldown and
 * circuit-breaker effects, before enabling the policy.
 *
 * @author stephen
 */
public class GatewayRoutePreviewService {
    private static List<GatewayRoutePreviewAttemptView> toAttemptViews(GatewayAttemptPlan plan) {
        var views = new ArrayList<GatewayRoutePreviewAttemptView>();
        int order = 1;
        for (var attempt : plan.orderedAttempts()) {
            views.add(toAttemptView(attempt, order++));
        }
        return views;
    }

    private static GatewayRoutePreviewAttemptView toAttemptView(PlannedAttempt attempt, int order) {
        var view = new GatewayRoutePreviewAttemptView();
        view.order = order;
        view.pool = attempt.pool() == null || attempt.pool().isBlank() ? GatewayRoutingConstants.POOL_DEFAULT : attempt.pool();
        view.providerId = attempt.provider().id;
        view.providerName = attempt.provider().name;
        view.modelId = attempt.modelId();
        view.upstreamModel = attempt.upstreamModel();
        view.stage = attempt.stage().name();
        view.crossPoolOverflow = attempt.crossPoolOverflow();
        return view;
    }

    private static GatewayEndpointType parseEndpoint(String value) {
        var trimmed = trimToNull(value);
        if (trimmed == null) return GatewayEndpointType.CHAT_COMPLETIONS;
        var endpoint = GatewayEndpointType.fromAlias(trimmed);
        if (endpoint == null) throw new BadRequestException("unsupported endpoint: " + value
                + " (allowed: chat.completions, responses, messages)");
        if (endpoint != GatewayEndpointType.CHAT_COMPLETIONS && endpoint != GatewayEndpointType.RESPONSES
                && endpoint != GatewayEndpointType.MESSAGES) {
            throw new BadRequestException("route preview only covers chat.completions, responses and messages, got: " + value);
        }
        return endpoint;
    }

    @Inject
    GatewayRoutingEngine routingEngine;

    @Inject
    GatewayModelFailover failover;

    @Inject
    GatewayOverflowCircuitBreaker overflowCircuitBreaker;

    @Inject
    UserStore userStore;

    public GatewayRoutePreviewView preview(GatewayRoutePreviewRequest request, String userId) {
        GatewayAdminGuard.requireAdmin(userStore, userId);
        if (request == null) throw new BadRequestException("route preview request is required");
        var model = trimToNull(request.model);
        if (model == null) throw new BadRequestException("model is required");
        var plane = GatewayTrafficPlane.parse(request.plane);
        var endpoint = parseEndpoint(request.endpoint);

        // overflowAllowed defaults to the live breaker state, so a preview shows what a request arriving now
        // would do; an explicit false previews the plan as if the kill switch were engaged
        var overflowAllowed = request.overflowAllowed == null
                ? !overflowCircuitBreaker.isOpen()
                : request.overflowAllowed;
        var plan = routingEngine.planAttempts(model, endpoint, plane,
                failover::isUnhealthy, failover::isQuotaCooledDown, overflowAllowed);

        var view = new GatewayRoutePreviewView();
        view.plane = plane.wireName();
        view.model = model;
        view.endpoint = endpoint.id;
        view.policyActive = plan.policyActive();
        view.primaryPools = plan.primaryPools();
        view.overflowReason = plan.overflowReason();
        view.overflowSuppressed = !overflowAllowed;
        view.attempts = toAttemptViews(plan);
        return view;
    }
}
