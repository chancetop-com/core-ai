package ai.core.server.gateway;

import ai.core.api.server.gateway.GatewayAvailableModelView;
import ai.core.decision.DecisionModelHint;
import ai.core.server.domain.GatewayModelConfig;
import ai.core.server.domain.GatewayProviderConfig;
import ai.core.tool.tools.MediaModelHint;
import core.framework.inject.Inject;
import core.framework.web.exception.BadRequestException;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static ai.core.server.gateway.GatewayRouteSupport.prefixModel;
import static ai.core.server.gateway.GatewayRouteSupport.stripPrefix;
import static ai.core.server.gateway.GatewaySupport.hasText;

public class GatewayRoutingEngine {
    // model/provider configs change rarely; short TTL keeps the proxy hot path off Mongo
    private static final long CACHE_TTL_NANOS = Duration.ofSeconds(5).toNanos();

    @Inject
    GatewayProviderStore providerStore;
    @Inject
    GatewayModelStore modelStore;

    private volatile Snapshot cache;

    public List<GatewayPublishedModel> models() {
        var data = new ArrayList<GatewayPublishedModel>();
        var snapshot = snapshot();
        var models = registeredModels(snapshot, null);
        if (!models.isEmpty()) {
            var seen = new HashSet<String>();
            // duplicate modelIds across providers are failover routes; publish the highest priority one
            for (var route : models) {
                if (seen.add(route.model.modelId)) {
                    data.add(new GatewayPublishedModel(route.model.modelId, route.provider.name, route.model.contextWindow));
                }
            }
        } else {
            var seen = new HashSet<String>();
            for (var provider : snapshot.providers) {
                addLegacyModel(data, seen, provider, provider.defaultChatModel);
                addLegacyModel(data, seen, provider, provider.defaultResponsesModel);
            }
        }
        return data;
    }

    public List<GatewayAvailableModelView> availableModels() {
        var data = new ArrayList<GatewayAvailableModelView>();
        var snapshot = snapshot();
        var models = registeredModels(snapshot, null);
        if (!models.isEmpty()) {
            var seen = new HashSet<String>();
            for (var route : models) {
                if (seen.add(route.model.modelId)) data.add(availableModel(route));
            }
            return data;
        }
        var seen = new HashSet<String>();
        for (var provider : snapshot.providers) {
            addLegacyAvailableModel(data, seen, provider, provider.defaultChatModel, GatewayModelService.ENDPOINT_CHAT_COMPLETIONS);
            addLegacyAvailableModel(data, seen, provider, provider.defaultResponsesModel, GatewayModelService.ENDPOINT_RESPONSES);
        }
        return data;
    }

    public GatewayRoute route(String requestedModel, GatewayEndpointType endpoint) {
        var snapshot = snapshot();
        if (snapshot.providers.isEmpty()) throw new BadRequestException("no enabled gateway providers configured");
        var registeredModels = registeredModels(snapshot, null);
        var endpointModels = registeredModels.stream()
                .filter(route -> supportsEndpoint(route.model, endpoint))
                .toList();

        if (hasText(requestedModel)) {
            var modelRoute = endpointModels.stream()
                    .filter(route -> requestedModel.equals(route.model.modelId))
                    .findFirst();
            if (modelRoute.isPresent()) {
                var route = modelRoute.get();
                return new GatewayRoute(route.provider, route.model.upstreamModel, route.model);
            }
            // "provider/model" prefixed format (e.g. deepseek/deepseek-v4-flash): resolve the registered
            // model whose provider prefix + modelId matches, so legacy-style requests still route through
            // gateway models instead of being rejected or falling back to the static provider
            var prefixedRoute = endpointModels.stream()
                    .filter(route -> hasText(route.provider.modelPrefix)
                            && requestedModel.equals(route.provider.modelPrefix + route.model.modelId))
                    .findFirst();
            if (prefixedRoute.isPresent()) {
                var route = prefixedRoute.get();
                return new GatewayRoute(route.provider, route.model.upstreamModel, route.model);
            }
            var modelExists = !registeredModels.isEmpty()
                    && registeredModels.stream().anyMatch(route -> requestedModel.equals(route.model.modelId));
            // name the endpoint too: "does not support endpoint: <model>" reads as if the model were the
            // endpoint and hides which endpoint_types registration is actually missing
            if (modelExists) throw new BadRequestException("gateway model does not support endpoint, model=" + requestedModel
                    + ", endpoint=" + endpoint.id + ", registered=" + registeredEndpoints(registeredModels, requestedModel));
            // a disabled model must not be served by provider-prefix or provider-fallback routing either
            if (isDisabled(requestedModel)) throw new BadRequestException("gateway model is disabled: " + requestedModel);
            // Anthropic clients send names the gateway does not register (Claude Code sends claude-*)
            var messagesFallback = endpoint == GatewayEndpointType.MESSAGES ? messagesFallbackRoute(endpointModels) : null;
            if (messagesFallback != null) return messagesFallback;
            if (!registeredModels.isEmpty()) throw new BadRequestException("no enabled gateway model matches model: " + requestedModel);
            return legacyRoute(requestedModel, endpoint, snapshot.providers);
        }

        if (!endpointModels.isEmpty()) {
            var route = endpointModels.get(0);
            return new GatewayRoute(route.provider, route.model.upstreamModel, route.model);
        }
        if (!registeredModels.isEmpty()) throw new BadRequestException("no enabled gateway model configured for endpoint: " + endpoint.id);
        return legacyRoute(null, endpoint, snapshot.providers);
    }

    public GatewayRoute registeredRoute(String requestedModel) {
        return GatewayRouteSupport.uniqueRoute(requestedModel, registeredModels(snapshot(), null));
    }

    public void invalidate() {
        cache = null;
    }

    public boolean hasEnabledProviders() {
        return !snapshot().providers.isEmpty();
    }

    public GatewayProviderConfig provider(String providerId) {
        if (!hasText(providerId)) throw new BadRequestException("gateway provider ID is required");
        return snapshot().providers.stream()
                .filter(provider -> providerId.equals(provider.id))
                .findFirst()
                .orElseThrow(() -> new BadRequestException("gateway provider is unavailable for video task: " + providerId));
    }

    public GatewayProviderConfig jobProvider(String providerId) {
        if (!hasText(providerId)) throw new BadRequestException("gateway provider ID is required");
        return providerStore.get(providerId)
                .orElseThrow(() -> new BadRequestException("gateway provider is unavailable for video task: " + providerId));
    }

    /**
     * Enabled media models (image or video) with their upstream names, used to inject gateway-aware
     * hints into the generate_image / generate_video tool descriptions.
     */
    public List<MediaModelHint> mediaModelHints(GatewayEndpointType endpoint) {
        return hints(registeredModels(snapshot(), endpoint));
    }

    /**
     * Catalog view: only models that explicitly declare this endpoint. A model with no endpoint types
     * stays routable on every endpoint for backwards compatibility, but a chat model must not be offered
     * as an image/video choice in the desktop settings or in a tool description.
     */
    public List<MediaModelHint> explicitMediaModelHints(GatewayEndpointType endpoint) {
        return hints(registeredModels(snapshot(), endpoint).stream()
                .filter(route -> route.model.endpointTypes != null && !route.model.endpointTypes.isEmpty())
                .toList());
    }

    public List<DecisionModelHint> decisionModelHints() {
        var hints = new LinkedHashMap<String, DecisionModelHint>();
        for (var route : registeredModels(snapshot(), GatewayEndpointType.DECISION)) {
            hints.putIfAbsent(route.model.modelId, new DecisionModelHint(route.model.modelId, route.model.displayName, route.provider.name, route.model.upstreamModel));
        }
        return List.copyOf(hints.values());
    }

    public boolean hasDecisionModel() {
        if (!decisionModelHints().isEmpty()) return true;
        var snapshot = snapshot();
        return registeredModels(snapshot, null).isEmpty()
                && snapshot.providers.stream().anyMatch(provider -> hasText(provider.defaultDecisionModel));
    }

    private List<MediaModelHint> hints(List<RegisteredGatewayModel> routes) {
        return routes.stream()
                .map(route -> new MediaModelHint(route.model.modelId, route.model.upstreamModel,
                        route.provider.name == null ? null : route.provider.name, route.model.displayName))
                .toList();
    }

    /**
     * Whether any gateway model (enabled or not) is registered under this modelId —
     * lets callers distinguish "never registered" from "registered but disabled".
     */
    public boolean knowsModel(String modelId) {
        if (!hasText(modelId)) return false;
        return snapshot().models.stream().anyMatch(model -> modelId.equals(model.modelId));
    }

    /**
     * Whether this registered modelId was explicitly disabled by an admin. Lets a request that names a
     * disabled model fail with that reason, instead of the misleading "no enabled gateway model matches"
     * or a legacy provider-prefix route that silently keeps serving it.
     */
    public boolean isDisabled(String modelId) {
        if (!hasText(modelId)) return false;
        return snapshot().models.stream()
                .anyMatch(model -> modelId.equals(model.modelId) && Boolean.FALSE.equals(model.enabled));
    }

    /**
     * Whether this modelId currently resolves to an enabled model on an enabled provider.
     * Accepts the "provider/model" prefixed format too, so per-model config (reasoning effort,
     * response format, pricing) applies to legacy-style request model names as well.
     */
    public GatewayModelConfig modelConfig(String modelId) {
        if (!hasText(modelId)) return null;
        var snapshot = snapshot();
        var providersById = providersById(snapshot.providers);
        return snapshot.models.stream()
                .filter(model -> modelId.equals(model.modelId)
                        || prefixedModelId(model, providersById.get(model.providerId), modelId))
                .findFirst()
                .orElse(null);
    }

    private boolean prefixedModelId(GatewayModelConfig model, GatewayProviderConfig provider, String modelId) {
        return provider != null && hasText(provider.modelPrefix)
                && modelId.equals(provider.modelPrefix + model.modelId);
    }

    /**
     * The gateway's default chat model id: the enabled chat.completions model marked default,
     * or the highest-priority one when no default is marked. Null when the gateway has no
     * routable chat model, so callers can fall back to their own configuration.
     */
    public String defaultChatModelId() {
        // both chat.completions and responses serve chat turns; a responses-only model (e.g. KIE
        // gpt-6.1-sol) is still a valid default for agents that leave the model unset
        var models = registeredModels(snapshot(), null).stream()
                .filter(route -> supportsEndpoint(route.model, GatewayEndpointType.CHAT_COMPLETIONS)
                        || supportsEndpoint(route.model, GatewayEndpointType.RESPONSES))
                .toList();
        if (models.isEmpty()) return null;
        return models.stream()
                .filter(route -> Boolean.TRUE.equals(route.model.isDefault))
                .findFirst()
                .map(route -> route.model.modelId)
                .orElse(models.getFirst().model.modelId);
    }

    /**
     * Ordered fallback models declared on this gateway model, as configured by an admin.
     * Disabled models are returned too: the caller resolves each candidate against the live
     * route (endpoint/provider checks) and skips the ones that cannot serve the request.
     */
    public List<GatewayModelConfig> fallbackModels(String modelId) {
        if (!hasText(modelId)) return List.of();
        var snapshot = snapshot();
        var primary = snapshot.models.stream()
                .filter(model -> modelId.equals(model.modelId))
                .findFirst()
                .orElse(null);
        return fallbackModels(snapshot, primary);
    }

    private List<GatewayModelConfig> fallbackModels(Snapshot snapshot, GatewayModelConfig primary) {
        if (primary == null || primary.fallbackModelIds == null || primary.fallbackModelIds.isEmpty()) return List.of();

        var modelsById = new LinkedHashMap<String, GatewayModelConfig>();
        for (var model : snapshot.models) {
            if (hasText(model.modelId)) modelsById.putIfAbsent(model.modelId, model);
        }
        var fallbacks = new ArrayList<GatewayModelConfig>();
        var seen = new HashSet<String>();
        for (var fallbackId : primary.fallbackModelIds) {
            if (!hasText(fallbackId) || fallbackId.equals(primary.modelId) || !seen.add(fallbackId)) continue;
            var fallback = modelsById.get(fallbackId);
            if (fallback != null) fallbacks.add(fallback);
        }
        return fallbacks;
    }

    /**
     * Same as {@link #fallbackModels(String)} for the exact model row that served the request,
     * which matters when the same modelId is registered on several providers as failover routes.
     */
    public List<GatewayModelConfig> fallbackModelsOf(GatewayModelConfig primary) {
        return fallbackModels(snapshot(), primary);
    }

    public boolean isRoutable(String modelId) {
        if (!hasText(modelId)) return false;
        return registeredModels(snapshot(), null).stream().anyMatch(route -> modelId.equals(route.model.modelId));
    }

    private Snapshot snapshot() {
        var current = cache;
        if (current != null && System.nanoTime() - current.createdAt < CACHE_TTL_NANOS) return current;
        var refreshed = new Snapshot(enabledProviders(), allModels(), System.nanoTime());
        cache = refreshed;
        return refreshed;
    }

    private List<String> registeredEndpoints(List<RegisteredGatewayModel> registeredModels, String modelId) {
        return registeredModels.stream()
                .filter(route -> modelId.equals(route.model.modelId))
                .findFirst()
                .map(route -> route.model.endpointTypes)
                .orElse(List.of());
    }

    private List<RegisteredGatewayModel> registeredModels(Snapshot snapshot, GatewayEndpointType endpoint) {
        var providersById = providersById(snapshot.providers);
        return snapshot.models.stream()
                .filter(model -> !Boolean.FALSE.equals(model.enabled) && hasText(model.modelId) && hasText(model.upstreamModel)
                        && (endpoint == null || supportsEndpoint(model, endpoint)))
                .map(model -> new RegisteredGatewayModel(model, providersById.get(model.providerId)))
                .filter(route -> route.provider != null)
                .sorted(Comparator
                        .comparingLong((RegisteredGatewayModel route) -> route.model.priority == null ? 100L : route.model.priority)
                        .thenComparing(route -> route.model.modelId)
                        .thenComparing(route -> route.provider.name == null ? "" : route.provider.name)
                        .thenComparing(route -> route.model.id == null ? "" : route.model.id))
                .toList();
    }

    private Map<String, GatewayProviderConfig> providersById(List<GatewayProviderConfig> providers) {
        var providersById = new LinkedHashMap<String, GatewayProviderConfig>();
        for (var provider : providers) {
            if (hasText(provider.id)) providersById.putIfAbsent(provider.id, provider);
        }
        return providersById;
    }

    private GatewayRoute legacyRoute(String requestedModel, GatewayEndpointType endpoint, List<GatewayProviderConfig> providers) {
        if (hasText(requestedModel)) {
            var byPrefix = providers.stream()
                    .filter(provider -> hasText(provider.modelPrefix) && requestedModel.startsWith(provider.modelPrefix))
                    .max(Comparator.comparingInt(provider -> provider.modelPrefix.length()));
            if (byPrefix.isPresent()) {
                var provider = byPrefix.get();
                var upstreamModel = resolveUpstreamModel(requestedModel, provider, endpoint);
                return new GatewayRoute(provider, upstreamModel);
            }
            var fallback = providers.stream().filter(provider -> !hasText(provider.modelPrefix)).findFirst();
            if (fallback.isPresent()) return new GatewayRoute(fallback.get(), requestedModel);
            throw new BadRequestException("no enabled gateway provider matches model: " + requestedModel);
        }

        for (var provider : providers) {
            var defaultModel = defaultModel(provider, endpoint);
            if (hasText(defaultModel)) return new GatewayRoute(provider, stripPrefix(defaultModel, provider.modelPrefix));
        }
        // no provider default model configured — pick the model marked default or the first available model
        var models = registeredModels(snapshot(), endpoint);
        for (var model : models) {
            if (Boolean.TRUE.equals(model.model.isDefault)) {
                return new GatewayRoute(model.provider, model.model.upstreamModel, model.model);
            }
        }
        if (!models.isEmpty()) {
            var first = models.get(0);
            return new GatewayRoute(first.provider, first.model.upstreamModel, first.model);
        }
        throw new BadRequestException("model is required");
    }

    private List<GatewayProviderConfig> enabledProviders() {
        return providerStore.listAll().stream()
                .filter(provider -> !Boolean.FALSE.equals(provider.enabled))
                .toList();
    }

    private List<GatewayModelConfig> allModels() {
        if (modelStore == null) return List.of();
        return modelStore.listAll();
    }

    private void addLegacyModel(List<GatewayPublishedModel> data, Set<String> seen, GatewayProviderConfig provider, String model) {
        if (!hasText(model)) return;
        var modelId = prefixModel(stripPrefix(model, provider.modelPrefix), provider.modelPrefix);
        if (seen.add(modelId)) data.add(new GatewayPublishedModel(modelId, provider.name, null));
    }

    private void addLegacyAvailableModel(List<GatewayAvailableModelView> data, Set<String> seen, GatewayProviderConfig provider, String model, String endpointType) {
        if (!hasText(model)) return;
        var view = new GatewayAvailableModelView();
        view.modelId = prefixModel(stripPrefix(model, provider.modelPrefix), provider.modelPrefix);
        view.providerName = provider.name;
        view.endpointTypes = List.of(endpointType);
        if (seen.add(view.modelId)) data.add(view);
    }

    private GatewayAvailableModelView availableModel(RegisteredGatewayModel route) {
        var view = new GatewayAvailableModelView();
        view.modelId = route.model.modelId;
        view.displayName = route.model.displayName;
        view.providerName = route.provider.name;
        view.endpointTypes = route.model.endpointTypes;
        view.contextWindow = route.model.contextWindow;
        view.supportsVision = route.model.supportsVision;
        view.supportsVideo = route.model.supportsVideo;
        view.supportsFile = route.model.supportsFile;
        view.reasoningEfforts = route.model.reasoningEfforts;
        return view;
    }

    private String defaultModel(GatewayProviderConfig provider, GatewayEndpointType endpoint) {
        return switch (endpoint) {
            case CHAT_COMPLETIONS, MESSAGES -> provider.defaultChatModel;
            case RESPONSES -> provider.defaultResponsesModel;
            case IMAGE_GENERATION, IMAGE_EDIT -> provider.defaultImageModel;
            case VIDEO_GENERATION -> provider.defaultVideoModel;
            case AUDIO_TRANSCRIPTION, AUDIO_SPEECH -> null; case DECISION -> provider.defaultDecisionModel;
        };
    }

    private GatewayRoute messagesFallbackRoute(List<RegisteredGatewayModel> endpointModels) {
        return endpointModels.stream().filter(route -> Boolean.TRUE.equals(route.model.messagesFallback))
                .findFirst()
                .map(route -> new GatewayRoute(route.provider, route.model.upstreamModel, route.model)).orElse(null);
    }
    private boolean supportsEndpoint(GatewayModelConfig model, GatewayEndpointType endpoint) {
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
    private String resolveUpstreamModel(String requestedModel, GatewayProviderConfig provider, GatewayEndpointType endpoint) {
        var upstreamModel = requestedModel.substring(provider.modelPrefix.length());
        if (!upstreamModel.isBlank()) return upstreamModel;
        var model = defaultModel(provider, endpoint);
        if (!hasText(model)) throw new BadRequestException("model is required after gateway prefix: " + provider.modelPrefix);
        return model;
    }
    record RegisteredGatewayModel(GatewayModelConfig model, GatewayProviderConfig provider) { }
    private record Snapshot(List<GatewayProviderConfig> providers, List<GatewayModelConfig> models, long createdAt) { }
}
