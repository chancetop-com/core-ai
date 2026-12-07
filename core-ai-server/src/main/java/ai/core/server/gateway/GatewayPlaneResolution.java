package ai.core.server.gateway;

import java.util.HashSet;
import java.util.List;
import java.util.Objects;

import static ai.core.server.gateway.GatewaySupport.hasText;

/**
 * Plane-scoped view of a gateway snapshot: which registered models a traffic plane can route, whether a
 * model is routable in it at all, and the single route when the plane serves it unambiguously.
 *
 * @author stephen
 */
final class GatewayPlaneResolution {
    private static final GatewayAttemptPlanner ATTEMPT_PLANNER = new GatewayAttemptPlanner();

    /**
     * Registered models reachable in a plane. Null plane, or a policy that does not scope chat traffic,
     * keeps the legacy catalog: without plane routing every registered model is reachable.
     */
    static List<GatewayRoutingEngine.RegisteredGatewayModel> planeModels(GatewayRoutingEngine engine,
                                                                        GatewayRoutingEngine.Snapshot snapshot,
                                                                        GatewayTrafficPlane plane) {
        var registered = engine.registeredModels(snapshot, null);
        if (!isPlaneScoped(snapshot, plane)) return registered;
        var reachable = new HashSet<String>();
        for (var candidate : ATTEMPT_PLANNER.chatCandidates(snapshot, plane)) {
            if (hasText(candidate.modelId())) reachable.add(candidate.modelId());
        }
        return registered.stream().filter(route -> reachable.contains(route.model().modelId)).toList();
    }

    /** A plane filter applies only while the policy scopes chat traffic; otherwise every model stays reachable. */
    static boolean isPlaneScoped(GatewayRoutingEngine.Snapshot snapshot, GatewayTrafficPlane plane) {
        return plane != null && isPlaneRoutingActive(snapshot);
    }

    /**
     * The single route a plane would serve this model with, or null when the plane can serve it in more
     * than one way (several providers in the pool, an overflow candidate, or a configured fallback model).
     * Callers that attribute a client-reported span use {@link GatewayRoutingEngine.PlaneRoute#routable()}
     * to tell "not a gateway model" from "ambiguous", and must not guess a provider in the latter case.
     */
    static GatewayRoutingEngine.PlaneRoute uniqueRouteForPlane(GatewayRoutingEngine engine,
                                                               GatewayRoutingEngine.Snapshot snapshot,
                                                               String requestedModel, GatewayTrafficPlane plane) {
        if (!hasText(requestedModel) || plane == null) return new GatewayRoutingEngine.PlaneRoute(false, null);
        if (!isPlaneRoutingActive(snapshot)) {
            var registered = engine.registeredModels(snapshot, null);
            return new GatewayRoutingEngine.PlaneRoute(GatewayRouteSupport.matchesAny(requestedModel, registered),
                    GatewayRouteSupport.uniqueRoute(requestedModel, registered));
        }
        var chat = planOrNull(engine, snapshot, requestedModel, GatewayEndpointType.CHAT_COMPLETIONS, plane);
        var responses = planOrNull(engine, snapshot, requestedModel, GatewayEndpointType.RESPONSES, plane);
        var routable = chat != null || responses != null;
        var chatRoute = singleAttemptRoute(chat);
        var responsesRoute = singleAttemptRoute(responses);
        // a client-reported span does not name the endpoint that served it, so the route is only known when
        // every endpoint that can serve the model resolves to one attempt and those attempts agree
        if (chat != null && chatRoute == null) return new GatewayRoutingEngine.PlaneRoute(routable, null);
        if (responses != null && responsesRoute == null) return new GatewayRoutingEngine.PlaneRoute(routable, null);
        if (chatRoute != null && responsesRoute != null && !sameRoute(chatRoute, responsesRoute)) {
            return new GatewayRoutingEngine.PlaneRoute(routable, null);
        }
        return new GatewayRoutingEngine.PlaneRoute(routable, chatRoute != null ? chatRoute : responsesRoute);
    }

    /** Whether this modelId can be served at all in the plane, regardless of which provider answers. */
    static boolean isRoutableInPlane(GatewayRoutingEngine engine, GatewayRoutingEngine.Snapshot snapshot,
                                     String modelId, GatewayTrafficPlane plane) {
        if (!hasText(modelId) || plane == null) return false;
        if (!isPlaneRoutingActive(snapshot)) return GatewayRouteSupport.matchesAny(modelId, engine.registeredModels(snapshot, null));
        return planOrNull(engine, snapshot, modelId, GatewayEndpointType.CHAT_COMPLETIONS, plane) != null
                || planOrNull(engine, snapshot, modelId, GatewayEndpointType.RESPONSES, plane) != null;
    }

    private static GatewayRoute singleAttemptRoute(GatewayAttemptPlan plan) {
        if (plan == null || plan.orderedAttempts().size() != 1) return null;
        var attempt = plan.orderedAttempts().getFirst();
        return new GatewayRoute(attempt.provider(), attempt.upstreamModel(), attempt.modelConfig());
    }

    private static boolean sameRoute(GatewayRoute left, GatewayRoute right) {
        return Objects.equals(left.provider().id, right.provider().id)
                && Objects.equals(left.upstreamModel(), right.upstreamModel());
    }

    private static GatewayAttemptPlan planOrNull(GatewayRoutingEngine engine, GatewayRoutingEngine.Snapshot snapshot,
                                                 String requestedModel, GatewayEndpointType endpoint,
                                                 GatewayTrafficPlane plane) {
        try {
            return ATTEMPT_PLANNER.plan(engine, snapshot, requestedModel, endpoint, plane,
                    new GatewayAttemptPlanner.PlanOptions(null, null, true));
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static boolean isPlaneRoutingActive(GatewayRoutingEngine.Snapshot snapshot) {
        return GatewayAttemptPlanner.isPolicyActiveFor(snapshot.policy(), GatewayEndpointType.CHAT_COMPLETIONS)
                || GatewayAttemptPlanner.isPolicyActiveFor(snapshot.policy(), GatewayEndpointType.RESPONSES);
    }

    private GatewayPlaneResolution() {
    }
}
