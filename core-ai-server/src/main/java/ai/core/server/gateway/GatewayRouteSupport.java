package ai.core.server.gateway;

import java.util.List;

import static ai.core.server.gateway.GatewaySupport.hasText;

/**
 * Model-name and registered-route lookups shared with {@link GatewayRoutingEngine}.
 *
 * @author stephen
 */
final class GatewayRouteSupport {
    /**
     * The single route registered for this requested model (bare modelId, or the legacy "provider-prefix + modelId"
     * form). Null when the model is unknown or registered on several providers: after-the-fact attribution must not
     * guess which failover route actually served a call.
     */
    static GatewayRoute uniqueRoute(String requestedModel, List<GatewayRoutingEngine.RegisteredGatewayModel> routes) {
        if (!hasText(requestedModel)) return null;
        var matches = routes.stream().filter(route -> requestedModel.equals(route.model().modelId)).toList();
        if (matches.isEmpty()) {
            matches = routes.stream()
                    .filter(route -> hasText(route.provider().modelPrefix)
                            && requestedModel.equals(route.provider().modelPrefix + route.model().modelId))
                    .toList();
        }
        if (matches.size() != 1) return null;
        var route = matches.getFirst();
        return new GatewayRoute(route.provider(), route.model().upstreamModel, route.model());
    }

    static String stripPrefix(String model, String prefix) {
        if (hasText(prefix) && hasText(model) && model.startsWith(prefix)) {
            return model.substring(prefix.length());
        }
        return model;
    }

    static String prefixModel(String model, String prefix) {
        if (!hasText(prefix) || !hasText(model) || model.startsWith(prefix)) return model;
        return prefix + model;
    }

    private GatewayRouteSupport() {
    }
}
