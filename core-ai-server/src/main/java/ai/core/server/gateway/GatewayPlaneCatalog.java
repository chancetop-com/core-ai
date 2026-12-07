package ai.core.server.gateway;

import ai.core.api.server.gateway.GatewayAvailableModelView;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;

import static ai.core.server.gateway.GatewayRouteSupport.addLegacyAvailableModel;
import static ai.core.server.gateway.GatewayRouteSupport.addLegacyModel;
import static ai.core.server.gateway.GatewayRouteSupport.availableModel;

/**
 * Builds the model catalogs a traffic plane can reach, for the proxy surface and for administrative views.
 *
 * @author stephen
 */
final class GatewayPlaneCatalog {
    /** Models published on a plane's surface; null plane keeps the unfiltered legacy catalog. */
    static List<GatewayPublishedModel> published(GatewayRoutingEngine engine, GatewayRoutingEngine.Snapshot snapshot,
                                                 GatewayTrafficPlane plane) {
        var data = new ArrayList<GatewayPublishedModel>();
        var models = GatewayPlaneResolution.planeModels(engine, snapshot, plane);
        if (!models.isEmpty() || GatewayPlaneResolution.isPlaneScoped(snapshot, plane)) {
            var seen = new HashSet<String>();
            // duplicate modelIds across providers are failover routes; publish the highest priority one
            for (var route : models) {
                if (seen.add(route.model().modelId)) {
                    data.add(new GatewayPublishedModel(route.model().modelId, route.provider().name, route.model().contextWindow));
                }
            }
        } else {
            var seen = new HashSet<String>();
            for (var provider : snapshot.providers()) {
                addLegacyModel(data, seen, provider, provider.defaultChatModel);
                addLegacyModel(data, seen, provider, provider.defaultResponsesModel);
            }
        }
        return data;
    }

    /** Models a plane can route; null plane keeps the unfiltered legacy catalog. */
    static List<GatewayAvailableModelView> available(GatewayRoutingEngine engine, GatewayRoutingEngine.Snapshot snapshot,
                                                     GatewayTrafficPlane plane) {
        var data = new ArrayList<GatewayAvailableModelView>();
        var models = GatewayPlaneResolution.planeModels(engine, snapshot, plane);
        if (!models.isEmpty() || GatewayPlaneResolution.isPlaneScoped(snapshot, plane)) {
            var seen = new HashSet<String>();
            for (var route : models) {
                if (seen.add(route.model().modelId)) data.add(availableModel(route));
            }
            return data;
        }
        var seen = new HashSet<String>();
        for (var provider : snapshot.providers()) {
            addLegacyAvailableModel(data, seen, provider, provider.defaultChatModel, GatewayModelService.ENDPOINT_CHAT_COMPLETIONS);
            addLegacyAvailableModel(data, seen, provider, provider.defaultResponsesModel, GatewayModelService.ENDPOINT_RESPONSES);
        }
        return data;
    }

    private GatewayPlaneCatalog() {
    }
}
