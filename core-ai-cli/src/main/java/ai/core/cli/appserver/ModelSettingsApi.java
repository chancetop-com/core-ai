package ai.core.cli.appserver;

import ai.core.api.server.gateway.GatewayAvailableModelView;
import ai.core.bootstrap.PropertySource;
import ai.core.cli.auth.AuthConfig;
import ai.core.cli.config.LlmProviderProfile;
import ai.core.cli.config.LlmProviderStore;
import ai.core.cli.config.ModelRegistry;
import ai.core.cli.config.ModelThinking;
import ai.core.cli.config.ProviderWiring;
import ai.core.cli.hub.model.ModelHubClient;
import ai.core.llm.LLMProvider;
import ai.core.llm.LLMProviderType;
import ai.core.llm.LLMProviders;
import ai.core.llm.providers.LiteLLMProvider;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Properties;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Model list / pick / thinking surface. Model identity is connectionId plus model id: after
 * separating connections into server and named direct profiles, the same model name can coexist
 * across connections without ambiguity.
 *
 * @author stephen
 */
class ModelSettingsApi {
    private static final Logger LOGGER = LoggerFactory.getLogger(ModelSettingsApi.class);
    private static final String SERVER_LABEL = "core-ai server";
    private static final Path DEFAULT_AGENT_PROPERTIES = Path.of(System.getProperty("user.home"), ".core-ai", "agent.properties");

    private static String defaultChatModelFor(String providerName) {
        try {
            return LLMProviders.getProviderDefaultChatModel(LLMProviderType.fromName(providerName));
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static Properties loadAgentProperties(Path file) throws IOException {
        var props = new Properties();
        if (file != null && Files.exists(file)) {
            try (var in = Files.newInputStream(file)) {
                props.load(in);
            }
        }
        return props;
    }

    private static boolean isSignedIn(AuthConfig auth) {
        return auth != null && auth.apiKey() != null && !auth.apiKey().isBlank();
    }

    private static List<GatewayAvailableModelView> fetchHubModels(AuthConfig auth) {
        return new ModelHubClient(auth.serverUrl(), auth.apiKey(), auth.insecure()).models().models;
    }

    private static boolean isServerId(String connId) {
        return LLMProviders.SERVER_CONNECTION_ID.equalsIgnoreCase(connId)
                || LLMProviderType.LITELLM.getName().equalsIgnoreCase(connId);
    }

    private static void putNullableText(ObjectNode node, String field, String value) {
        if (value != null) node.put(field, value);
        else node.putNull(field);
    }

    private final Deps deps;
    private final ModelListBuilder listBuilder;
    private final ThinkingSettingsApi thinking;

    ModelSettingsApi(EngineBootstrap bootstrap, EngineSessionRegistry registry) {
        this(new Deps(bootstrap.result.llmProviders, bootstrap.result.liteLLMProvider, bootstrap.providerStore,
                bootstrap.modelRegistry, bootstrap.props, ModelSessionAccess.of(registry),
                AuthConfig::load, ModelSettingsApi::fetchHubModels, DEFAULT_AGENT_PROPERTIES));
    }

    ModelSettingsApi(Deps deps) {
        this.deps = deps;
        this.listBuilder = new ModelListBuilder(deps.providers(), deps.providerStore(), deps.modelRegistry(),
                deps.serverModelFetcher(), this::defaultModelFor);
        this.thinking = new ThinkingSettingsApi(deps.providers(), deps.providerStore(), deps.agentPropertiesFile(),
                this::sessionConnectionId, this::defaultConnectionId,
                new ModelThinking(deps.providerStore(), deps.providers(), deps.agentPropertiesFile(), listBuilder::serverThinkingLevels));
    }

    ObjectNode list() {
        var auth = deps.authSupplier().get();
        var signedIn = isSignedIn(auth);
        return listBuilder.build(auth, signedIn, defaultConnectionId(signedIn));
    }

    ObjectNode get(ObjectNode params) {
        var auth = deps.authSupplier().get();
        var signedIn = isSignedIn(auth);
        var defaultConnId = defaultConnectionId(signedIn);
        var sessionId = Params.optionalText(params, "sessionId");
        if (sessionId != null) {
            var scoped = sessionModel(sessionId, auth, signedIn, defaultConnId);
            if (scoped != null) return scoped;
        }
        if (defaultConnId != null) {
            var model = defaultModelFor(defaultConnId);
            return buildModelGetNode(new ModelGetView(defaultConnId, model, "default", false, false,
                    null, null, null, defaultConnId), auth);
        }
        var node = Params.object();
        legacyModelGet(node);
        node.put("isOverride", false);
        node.put("stale", false);
        node.putNull("staleReason");
        node.putNull("defaultConnectionId");
        return node;
    }

    ObjectNode set(ObjectNode params) {
        var model = Params.requiredText(params, "model").trim();
        var sessionId = Params.optionalText(params, "sessionId");
        var requestedConnectionId = Params.optionalText(params, "connectionId");
        var requestedProvider = Params.optionalText(params, "provider");
        var signedIn = isSignedIn(deps.authSupplier().get());

        var connectionId = resolveSetConnectionId(model, requestedConnectionId, requestedProvider, sessionId, signedIn);
        if (sessionId == null && deps.providerStore().profile(connectionId).filter(LlmProviderProfile::runsOwnAgent).isPresent()) {
            throw RpcException.business("NOT_A_DEFAULT", "Antigravity can only be picked for a chat, because memory and subagents need a model");
        }
        var applied = deps.sessions().applyModel(model, connectionId, sessionId);
        if (sessionId == null) {
            persistDefaultModel(connectionId, model);
        }

        boolean listed = isModelListed(connectionId, model);
        var node = Params.object();
        node.put("connectionId", connectionId);
        node.put("provider", SessionModelStore.legacyProviderFor(connectionId));
        node.put("model", model);
        node.put("source", LLMProviders.SERVER_CONNECTION_ID.equals(connectionId) ? "server" : "direct");
        node.put("modelListed", listed);
        var array = node.putArray("appliedTo");
        applied.forEach(array::add);
        if (!listed) {
            var warn = LLMProviders.SERVER_CONNECTION_ID.equals(connectionId)
                    ? "model is not in the server's available model list"
                    : "model is not in this provider's saved model list";
            node.put("warn", warn);
        }
        return node;
    }

    ObjectNode thinkingGet(ObjectNode params) {
        return thinking.get(params, isSignedIn(deps.authSupplier().get()));
    }

    ObjectNode thinkingSet(ObjectNode params) {
        return thinking.set(params, isSignedIn(deps.authSupplier().get()));
    }

    private ObjectNode sessionModel(String sessionId, AuthConfig auth, boolean signedIn, String defaultConnId) {
        var session = deps.sessions().find(sessionId);
        if (session != null) {
            return liveSessionModel(session, auth, signedIn, defaultConnId);
        }
        var stored = deps.sessions().storedModel(sessionId);
        if (stored == null) return null;
        var resolved = deps.sessions().resolveStoredConnection(stored);
        if (resolved != null && !signedIn && LLMProviders.SERVER_CONNECTION_ID.equals(resolved.connectionId())) {
            resolved = null;
        }
        if (resolved != null) {
            var connId = resolved.connectionId();
            return buildModelGetNode(new ModelGetView(connId, stored.model, "session",
                    isOverrideConnection(connId, defaultConnId), false, null, null, null, defaultConnId), auth);
        }
        var fallbackModel = defaultConnId != null ? defaultModelFor(defaultConnId) : null;
        return buildModelGetNode(new ModelGetView(defaultConnId, fallbackModel, "fallback", false, true,
                "connection_missing", stored.effectiveConnectionId(), stored.model, defaultConnId), auth);
    }

    private ObjectNode liveSessionModel(EngineSession session, AuthConfig auth, boolean signedIn, String defaultConnId) {
        var agent = session.agent();
        var agentProvider = agent.getLLMProvider();
        var model = agent.getModel();
        if (model == null && agentProvider != null) {
            model = agentProvider.config.getModel();
        }
        var connId = resolveLiveConnectionId(agentProvider, signedIn);
        boolean stale = false;
        String staleReason = null;
        if (connId == null) {
            connId = fallbackLiveConnectionId(agentProvider);
            stale = true;
            staleReason = "provider_unresolved";
        }
        return buildModelGetNode(new ModelGetView(connId, model, "session",
                isOverrideConnection(connId, defaultConnId), stale, staleReason, null, null, defaultConnId), auth);
    }

    private String resolveLiveConnectionId(LLMProvider agentProvider, boolean signedIn) {
        if (agentProvider == null) return null;
        var id = deps.providers().getProviderId(agentProvider);
        if (id == null) return null;
        if (signedIn && LLMProviderType.LITELLM.getName().equalsIgnoreCase(id)) {
            return LLMProviders.SERVER_CONNECTION_ID;
        }
        return id;
    }

    private String fallbackLiveConnectionId(LLMProvider agentProvider) {
        if (agentProvider == null) return null;
        var type = deps.providers().getProviderType(agentProvider);
        if (type != null) {
            return type == LLMProviderType.LITELLM ? LLMProviders.SERVER_CONNECTION_ID : type.getName();
        }
        return agentProvider.name();
    }

    private boolean isOverrideConnection(String connId, String defaultConnId) {
        return connId != null && defaultConnId != null && !connId.equalsIgnoreCase(defaultConnId);
    }

    private ObjectNode buildModelGetNode(ModelGetView view, AuthConfig auth) {
        var node = Params.object();
        var connId = view.connectionId();
        if (connId != null) {
            populateConnectionFields(node, connId, auth);
        }
        if (view.model() != null && !view.model().isBlank()) node.put("model", view.model().trim());
        node.put("scope", view.scope());
        node.put("isOverride", view.isOverride());
        node.put("modelListed", isModelListed(connId, view.model()));
        node.put("stale", view.stale());
        putNullableText(node, "staleReason", view.staleReason());
        putNullableText(node, "requestedConnectionId", view.requestedConnectionId());
        putNullableText(node, "requestedModel", view.requestedModel());
        putNullableText(node, "defaultConnectionId", view.defaultConnectionId());
        return node;
    }

    private void populateConnectionFields(ObjectNode node, String connId, AuthConfig auth) {
        boolean isServer = isServerId(connId);
        var profile = isServer ? null : deps.providerStore().profile(connId).orElse(null);
        node.put("connectionId", isServer ? LLMProviders.SERVER_CONNECTION_ID : connId);
        node.put("provider", isServer ? LLMProviderType.LITELLM.getName() : connId);
        node.put("kind", isServer ? "server" : "direct");
        node.put("source", isServer ? "server" : profile != null ? "direct" : "local");
        node.put("label", isServer ? SERVER_LABEL : profile != null ? profile.labelOrType() : connId);
        var host = resolveEndpointHost(isServer, profile, auth);
        if (host != null && !host.isBlank()) node.put("endpointHost", host);
    }

    private String resolveEndpointHost(boolean isServer, LlmProviderProfile profile, AuthConfig auth) {
        if (isServer) return auth == null ? null : LlmProviderProfile.extractHost(auth.serverUrl());
        return profile == null ? null : profile.endpointHost();
    }

    private void legacyModelGet(ObjectNode node) {
        try {
            var loaded = loadAgentProperties(deps.agentPropertiesFile());
            var active = loaded.getProperty("active.provider");
            var prefix = active != null && !active.isBlank() ? active : "llm";
            node.put("provider", prefix);
            var model = loaded.getProperty(prefix + ".model");
            if (model == null || model.isBlank()) model = defaultChatModelFor(prefix);
            if (model != null && !model.isBlank()) node.put("model", model.trim());
        } catch (IOException e) {
            LOGGER.warn("failed to read active model: {}", e.getMessage());
        }
    }

    private String defaultConnectionId(boolean signedIn) {
        return ProviderWiring.resolveDefaultConnection(deps.providerStore(), deps.providers(), deps.props(), signedIn);
    }

    private String defaultModelFor(String connectionId) {
        if (connectionId == null || connectionId.isBlank()) return null;
        if (isServerId(connectionId)) return defaultServerModel();
        var profile = deps.providerStore().profile(connectionId).orElse(null);
        if (profile != null) return profile.effectiveDefaultModel();
        var provider = deps.providers().getProviderById(connectionId);
        if (provider != null && provider.config.getModel() != null && !provider.config.getModel().isBlank()) {
            return provider.config.getModel();
        }
        var configured = deps.props() == null ? null : deps.props().property(connectionId + ".model").orElse(null);
        return configured != null && !configured.isBlank() ? configured : defaultChatModelFor(connectionId);
    }

    private String defaultServerModel() {
        var stored = deps.providerStore().serverModel();
        if (stored != null && !stored.isBlank()) return stored;
        var props = deps.props();
        if (props != null) {
            var configured = props.property("litellm.model")
                    .orElseGet(() -> props.property("llm.model").orElse(null));
            if (configured != null && !configured.isBlank()) return configured;
        }
        return deps.liteLLMProvider() != null ? deps.liteLLMProvider().config.getModel() : null;
    }

    private String resolveSetConnectionId(String model, String requestedConnectionId, String requestedProvider,
                                          String sessionId, boolean signedIn) {
        var explicit = firstNonBlank(requestedConnectionId, requestedProvider);
        if (explicit != null) return resolveExplicitConnectionId(explicit, signedIn);
        if (sessionId != null) {
            var sessionConn = sessionConnectionId(sessionId, signedIn);
            if (sessionConn != null && deps.providers().getProviderById(sessionConn) != null) return sessionConn;
        }
        var registryConn = registryConnectionForModel(model);
        if (registryConn != null) return registryConn;
        var defaultConn = defaultConnectionId(signedIn);
        if (defaultConn != null && deps.providers().getProviderById(defaultConn) != null) return defaultConn;
        if (signedIn && deps.providers().getProviderById(LLMProviders.SERVER_CONNECTION_ID) != null) {
            return LLMProviders.SERVER_CONNECTION_ID;
        }
        throw RpcException.business("MODEL_UNKNOWN", "model is not in the registry: " + model);
    }

    private String firstNonBlank(String first, String second) {
        if (first != null && !first.isBlank()) return first.trim();
        if (second != null && !second.isBlank()) return second.trim();
        return null;
    }

    private String registryConnectionForModel(String model) {
        if (deps.modelRegistry() == null) return null;
        var regConn = deps.modelRegistry().getConnectionId(model);
        var normalized = SessionModelStore.normalizeConnectionId(regConn);
        if (normalized != null && deps.providers().getProviderById(normalized) != null) return normalized;
        return null;
    }

    private String resolveExplicitConnectionId(String explicit, boolean signedIn) {
        var normalized = SessionModelStore.normalizeConnectionId(explicit);
        if (LLMProviders.SERVER_CONNECTION_ID.equals(normalized)) {
            if (deps.providers().getProviderById(LLMProviders.SERVER_CONNECTION_ID) == null) {
                throw RpcException.business("MODEL_UNAVAILABLE", "provider is not configured: " + explicit);
            }
            return LLMProviders.SERVER_CONNECTION_ID;
        }
        var exact = deps.providers().getProviderById(normalized);
        if (exact != null) {
            var id = deps.providers().getProviderId(exact);
            return id != null ? id : normalized;
        }
        var byProfile = deps.providerStore().resolveProfile(explicit);
        if (byProfile.isPresent() && deps.providers().getProviderById(byProfile.get().id) != null) {
            return byProfile.get().id;
        }
        return resolveExplicitEnumConnectionId(explicit, signedIn);
    }

    private String resolveExplicitEnumConnectionId(String explicit, boolean signedIn) {
        try {
            var type = LLMProviderType.fromName(explicit);
            var byType = deps.providers().getProvider(type);
            if (byType != null) {
                if (signedIn && type == LLMProviderType.LITELLM) return LLMProviders.SERVER_CONNECTION_ID;
                var id = deps.providers().getProviderId(byType);
                return id != null ? id : type.getName();
            }
            throw RpcException.business("MODEL_UNAVAILABLE", "provider is not configured: " + type.getName());
        } catch (IllegalArgumentException e) {
            throw RpcException.business("MODEL_UNAVAILABLE", "provider is not configured: " + explicit, e);
        }
    }

    private boolean isModelListed(String connectionId, String model) {
        if (connectionId == null || model == null || model.isBlank()) return true;
        if (isServerId(connectionId)) {
            var cached = listBuilder.cachedServerModels();
            if (cached == null || cached.isEmpty()) return true;
            return cached.stream().anyMatch(m -> model.equals(m.modelId));
        }
        var profile = deps.providerStore().profile(connectionId).orElse(null);
        if (profile == null || profile.models.isEmpty()) return true;
        return profile.hasModel(model);
    }

    private void persistDefaultModel(String connectionId, String model) {
        if (LLMProviders.SERVER_CONNECTION_ID.equalsIgnoreCase(connectionId)) {
            deps.providerStore().setDefaultConnection(LLMProviders.SERVER_CONNECTION_ID);
            deps.providerStore().setServerModel(model);
            if (deps.liteLLMProvider() != null) deps.liteLLMProvider().config.setModel(model);
        } else {
            deps.providerStore().setDefaultConnection(connectionId);
            deps.providerStore().setDefaultModel(connectionId, model);
        }
        deps.providers().setDefaultProviderId(connectionId);
    }

    private String sessionConnectionId(String sessionId, boolean signedIn) {
        var session = deps.sessions().find(sessionId);
        if (session != null) {
            return resolveLiveConnectionId(session.agent().getLLMProvider(), signedIn);
        }
        var stored = deps.sessions().storedModel(sessionId);
        if (stored == null) return null;
        var resolved = deps.sessions().resolveStoredConnection(stored);
        if (resolved == null) return null;
        if (!signedIn && LLMProviders.SERVER_CONNECTION_ID.equals(resolved.connectionId())) return null;
        return resolved.connectionId();
    }

    record Deps(LLMProviders providers, LiteLLMProvider liteLLMProvider, LlmProviderStore providerStore,
                ModelRegistry modelRegistry, PropertySource props, ModelSessionAccess sessions,
                Supplier<AuthConfig> authSupplier,
                Function<AuthConfig, List<GatewayAvailableModelView>> serverModelFetcher,
                Path agentPropertiesFile) {
    }

    private record ModelGetView(String connectionId, String model, String scope, boolean isOverride,
                                boolean stale, String staleReason, String requestedConnectionId,
                                String requestedModel, String defaultConnectionId) {
    }
}
