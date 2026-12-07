package ai.core.server.gateway;

import ai.core.api.server.gateway.GatewayAvailableModelView;
import ai.core.server.domain.GatewayModelConfig;
import ai.core.server.domain.GatewayProviderConfig;
import ai.core.tool.tools.MediaModelHint;
import core.framework.web.exception.BadRequestException;

import java.util.List;
import java.util.Set;

import static ai.core.server.gateway.GatewaySupport.hasText;

/**
 * Model-name, endpoint compatibility, and view-mapping helpers shared with {@link GatewayRoutingEngine}.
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

    /** Whether any registered route answers this requested model (bare modelId or provider-prefixed form). */
    static boolean matchesAny(String requestedModel, List<GatewayRoutingEngine.RegisteredGatewayModel> routes) {
        if (!hasText(requestedModel)) return false;
        return routes.stream().anyMatch(route -> requestedModel.equals(route.model().modelId)
                || hasText(route.provider().modelPrefix)
                && requestedModel.equals(route.provider().modelPrefix + route.model().modelId));
    }

    static boolean supportsEndpoint(GatewayModelConfig model, GatewayEndpointType endpoint) {
        if (endpoint == GatewayEndpointType.DECISION) return model.endpointTypes != null && model.endpointTypes.contains(endpoint.id);
        if (model.endpointTypes == null || model.endpointTypes.isEmpty()) return true;
        if (endpoint == GatewayEndpointType.MESSAGES) {
            // the messages surface is an Anthropic client protocol: any chat-capable model can serve
            // it (the proxy bridges the request to that model's chat transport), not only native
            // anthropic models registered on the messages endpoint
            return model.endpointTypes.contains(GatewayModelService.ENDPOINT_MESSAGES)
                    || model.endpointTypes.contains(GatewayModelService.ENDPOINT_CHAT_COMPLETIONS);
        }
        return model.endpointTypes.contains(endpoint.id);
    }

    static String defaultModel(GatewayProviderConfig provider, GatewayEndpointType endpoint) {
        return switch (endpoint) {
            case CHAT_COMPLETIONS, MESSAGES -> provider.defaultChatModel;
            case RESPONSES -> provider.defaultResponsesModel;
            case IMAGE_GENERATION, IMAGE_EDIT -> provider.defaultImageModel;
            case VIDEO_GENERATION -> provider.defaultVideoModel;
            case AUDIO_TRANSCRIPTION, AUDIO_SPEECH -> null;
            case DECISION -> provider.defaultDecisionModel;
        };
    }

    static String resolveUpstreamModel(String requestedModel, GatewayProviderConfig provider, GatewayEndpointType endpoint) {
        var upstreamModel = requestedModel.substring(provider.modelPrefix.length());
        if (!upstreamModel.isBlank()) return upstreamModel;
        var model = defaultModel(provider, endpoint);
        if (!hasText(model)) throw new BadRequestException("model is required after gateway prefix: " + provider.modelPrefix);
        return model;
    }

    static List<MediaModelHint> hints(List<GatewayRoutingEngine.RegisteredGatewayModel> routes) {
        return routes.stream()
                .map(route -> new MediaModelHint(route.model().modelId, route.model().upstreamModel,
                        route.provider().name == null ? null : route.provider().name, route.model().displayName))
                .toList();
    }

    static void addLegacyModel(List<GatewayPublishedModel> data, Set<String> seen, GatewayProviderConfig provider, String model) {
        if (!hasText(model)) return;
        var modelId = prefixModel(stripPrefix(model, provider.modelPrefix), provider.modelPrefix);
        if (seen.add(modelId)) data.add(new GatewayPublishedModel(modelId, provider.name, null));
    }

    static void addLegacyAvailableModel(List<GatewayAvailableModelView> data, Set<String> seen,
                                        GatewayProviderConfig provider, String model, String endpointType) {
        if (!hasText(model)) return;
        var view = new GatewayAvailableModelView();
        view.modelId = prefixModel(stripPrefix(model, provider.modelPrefix), provider.modelPrefix);
        view.providerName = provider.name;
        view.endpointTypes = List.of(endpointType);
        if (seen.add(view.modelId)) data.add(view);
    }

    static GatewayAvailableModelView availableModel(GatewayRoutingEngine.RegisteredGatewayModel route) {
        var view = new GatewayAvailableModelView();
        view.modelId = route.model().modelId;
        view.displayName = route.model().displayName;
        view.providerName = route.provider().name;
        view.endpointTypes = route.model().endpointTypes;
        view.contextWindow = route.model().contextWindow;
        view.supportsVision = route.model().supportsVision;
        view.supportsVideo = route.model().supportsVideo;
        view.supportsFile = route.model().supportsFile;
        view.reasoningEfforts = route.model().reasoningEfforts;
        return view;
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
