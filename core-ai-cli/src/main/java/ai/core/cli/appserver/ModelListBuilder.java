package ai.core.cli.appserver;

import ai.core.api.server.gateway.GatewayAvailableModelView;
import ai.core.cli.auth.AuthConfig;
import ai.core.cli.config.LlmProviderProfile;
import ai.core.cli.config.LlmProviderStore;
import ai.core.cli.config.ModelRegistry;
import ai.core.cli.config.ModelThinking;
import ai.core.llm.LLMProviderType;
import ai.core.llm.LLMProviders;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Function;

/**
 * Builds {@code model/list} responses with grouped {@code connections[]} and backward-compatible
 * flat {@code models[]}, caching server hub models with a 60s TTL.
 *
 * @author stephen
 */
final class ModelListBuilder {
    private static final Logger LOGGER = LoggerFactory.getLogger(ModelListBuilder.class);
    private static final long SERVER_MODELS_TTL_MS = 60_000L;
    private static final String SERVER_LABEL = "core-ai server";

    private static boolean isServerId(String connId) {
        return LLMProviders.SERVER_CONNECTION_ID.equalsIgnoreCase(connId)
                || LLMProviderType.LITELLM.getName().equalsIgnoreCase(connId);
    }

    private static String firstListedServerModelId(List<GatewayAvailableModelView> serverModels, String modelId) {
        var candidate = modelId;
        while (true) {
            if (isServerModelListed(serverModels, candidate)) return candidate;
            var slash = candidate.indexOf('/');
            if (slash < 0) return null;
            candidate = candidate.substring(slash + 1);
        }
    }

    private static List<String> namedLevels(LlmProviderProfile profile, String model) {
        var levels = profile.reasoningLevelsFor(model);
        return levels.isEmpty() ? null : levels;
    }

    private static boolean isServerModelListed(List<GatewayAvailableModelView> serverModels, String modelId) {
        return serverModels.stream().anyMatch(model -> model.modelId != null && modelId.equals(model.modelId));
    }

    private final LLMProviders providers;
    private final LlmProviderStore providerStore;
    private final ModelRegistry modelRegistry;
    private final Function<AuthConfig, List<GatewayAvailableModelView>> serverModelFetcher;
    private final Function<String, String> defaultModelResolver;
    private volatile List<GatewayAvailableModelView> cachedServerModels;
    private volatile String lastServerModelsError;
    private volatile boolean lastServerFetchFailed;
    private volatile long serverModelsFetchedAt;

    ModelListBuilder(LLMProviders providers, LlmProviderStore providerStore, ModelRegistry modelRegistry,
                     Function<AuthConfig, List<GatewayAvailableModelView>> serverModelFetcher,
                     Function<String, String> defaultModelResolver) {
        this.providers = providers;
        this.providerStore = providerStore;
        this.modelRegistry = modelRegistry;
        this.serverModelFetcher = serverModelFetcher;
        this.defaultModelResolver = defaultModelResolver;
    }

    @edu.umd.cs.findbugs.annotations.SuppressFBWarnings("WOC_WRITE_ONLY_COLLECTION_LOCAL")
    ObjectNode build(AuthConfig auth, boolean signedIn, String defaultConnId) {
        var profiles = providerStore.profiles();
        var node = Params.object();
        String source = "local";
        if (signedIn) {
            source = profiles.isEmpty() ? "server" : "mixed";
        }
        node.put("source", source);
        if (defaultConnId != null) node.put("defaultConnectionId", defaultConnId);
        else node.putNull("defaultConnectionId");

        var connections = node.putArray("connections");
        var flatModels = node.putArray("models");
        var seenFlat = new HashSet<String>();
        var directIds = new HashSet<String>();

        if (signedIn) {
            appendServerConnection(connections, flatModels, seenFlat, auth);
        }
        for (var profile : profiles) {
            if (profile == null || profile.id == null || profile.id.isBlank()) continue;
            directIds.add(profile.id.toLowerCase(Locale.ROOT));
            appendDirectConnection(connections, flatModels, seenFlat, profile);
        }
        if (!signedIn && modelRegistry != null) {
            appendLocalRegistryModels(flatModels, seenFlat, directIds);
        }
        return node;
    }

    List<GatewayAvailableModelView> cachedServerModels() {
        return cachedServerModels;
    }

    /** The levels a server model declares; null when the server has not been asked or does not say. */
    List<String> serverThinkingLevels(String modelId) {
        var models = cachedServerModels;
        if (models == null) return null;
        return models.stream().filter(model -> modelId.equals(model.modelId)).findFirst()
                .map(model -> model.reasoningEfforts).orElse(null);
    }

    private void appendLocalRegistryModels(ArrayNode flatModels, Set<String> seenFlat, Set<String> directIds) {
        for (var entry : modelRegistry.getAllEntries()) {
            var connId = entry.effectiveConnectionId();
            if (connId == null) continue;
            var lower = connId.toLowerCase(Locale.ROOT);
            if (directIds.contains(lower) || isServerId(lower)) continue;
            putModel(flatModels, seenFlat, new ModelRow(entry.model(), null, connId, connId,
                    entry.effectiveLabel(), null, "local", null));
        }
    }

    private void appendServerConnection(ArrayNode connections, ArrayNode flatModels, Set<String> seenFlat, AuthConfig auth) {
        var serverModels = fetchServerModels(auth);
        var conn = connections.addObject();
        conn.put("connectionId", LLMProviders.SERVER_CONNECTION_ID);
        conn.put("kind", "server");
        conn.put("label", SERVER_LABEL);
        var host = LlmProviderProfile.extractHost(auth.serverUrl());
        if (host != null && !host.isBlank()) conn.put("endpointHost", host);
        var defaultModel = resolveServerDefaultModel(serverModels);
        if (defaultModel != null && !defaultModel.isBlank()) conn.put("defaultModel", defaultModel.trim());
        conn.put("status", lastServerFetchFailed ? "degraded" : "ready");
        if (lastServerFetchFailed && lastServerModelsError != null && !lastServerModelsError.isBlank()) {
            conn.put("error", lastServerModelsError);
        }
        var connModels = conn.putArray("models");
        if (serverModels == null) return;
        var seenConn = new HashSet<String>();
        for (var model : serverModels) {
            var row = new ModelRow(model.modelId, model.displayName, LLMProviders.SERVER_CONNECTION_ID,
                    LLMProviderType.LITELLM.getName(), model.providerName, model.providerName,
                    "server", ModelThinking.serverLevels(model.reasoningEfforts));
            putModel(connModels, seenConn, row);
            putModel(flatModels, seenFlat, row);
        }
    }

    private String resolveServerDefaultModel(List<GatewayAvailableModelView> serverModels) {
        var defaultModel = defaultModelResolver.apply(LLMProviders.SERVER_CONNECTION_ID);
        if (defaultModel != null && !defaultModel.isBlank()) {
            if (serverModels == null || serverModels.isEmpty()) return defaultModel;
            var listed = firstListedServerModelId(serverModels, defaultModel.trim());
            if (listed != null) return listed;
        }
        return serverModels != null && !serverModels.isEmpty() ? serverModels.getFirst().modelId : null;
    }

    private void appendDirectConnection(ArrayNode connections, ArrayNode flatModels, Set<String> seenFlat,
                                        LlmProviderProfile profile) {
        var conn = connections.addObject();
        conn.put("connectionId", profile.id);
        conn.put("kind", "direct");
        conn.put("label", profile.labelOrType());
        var host = profile.endpointHost();
        if (host != null && !host.isBlank()) conn.put("endpointHost", host);
        var defaultModel = profile.effectiveDefaultModel();
        if (defaultModel != null && !defaultModel.isBlank()) conn.put("defaultModel", defaultModel.trim());
        conn.put("status", providers.getProviderById(profile.id) != null ? "ready" : "missing");
        var connModels = conn.putArray("models");
        var seenConn = new HashSet<String>();
        for (var model : profile.models) {
            if (model == null || model.isBlank()) continue;
            var row = new ModelRow(model.trim(), null, profile.id, profile.id, profile.labelOrType(),
                    null, "direct", namedLevels(profile, model.trim()));
            putModel(connModels, seenConn, row);
            putModel(flatModels, seenFlat, row);
        }
        if (defaultModel != null && !defaultModel.isBlank()) {
            var row = new ModelRow(defaultModel.trim(), null, profile.id, profile.id, profile.labelOrType(),
                    null, "direct", namedLevels(profile, defaultModel.trim()));
            putModel(connModels, seenConn, row);
            putModel(flatModels, seenFlat, row);
        }
    }

    private void putModel(ArrayNode array, Set<String> seen, ModelRow row) {
        if (row.model() == null || row.model().isBlank()) return;
        var key = row.connectionId() + "\u0000" + row.model();
        if (!seen.add(key)) return;
        var item = array.addObject();
        item.put("model", row.model());
        item.put("connectionId", row.connectionId());
        item.put("providerType", row.providerType());
        item.put("source", row.source());
        if (row.displayName() != null && !row.displayName().isBlank()) item.put("displayName", row.displayName());
        if (row.upstreamProvider() != null && !row.upstreamProvider().isBlank()) {
            item.put("upstreamProvider", row.upstreamProvider());
        }
        if (row.provider() != null && !row.provider().isBlank()) item.put("provider", row.provider());
        // an empty list says that the model leaves no choice, none at all that nothing is known
        if (row.reasoningEfforts() != null) {
            var efforts = item.putArray("reasoningEfforts");
            row.reasoningEfforts().forEach(efforts::add);
        }
    }

    private List<GatewayAvailableModelView> fetchServerModels(AuthConfig auth) {
        var now = System.currentTimeMillis();
        if (serverModelsFetchedAt != 0 && now - serverModelsFetchedAt < SERVER_MODELS_TTL_MS) {
            return cachedServerModels;
        }
        try {
            if (auth != null && auth.apiKey() != null && !auth.apiKey().isBlank()
                    && auth.serverUrl() != null && !auth.serverUrl().isBlank()) {
                var fetched = serverModelFetcher.apply(auth);
                cachedServerModels = fetched;
                lastServerFetchFailed = false;
                lastServerModelsError = null;
                serverModelsFetchedAt = now;
                return fetched;
            }
        } catch (RuntimeException e) {
            LOGGER.warn("failed to fetch hub models: {}", e.getMessage());
            lastServerFetchFailed = true;
            lastServerModelsError = e.getMessage();
            serverModelsFetchedAt = now;
            return cachedServerModels;
        }
        cachedServerModels = null;
        lastServerFetchFailed = false;
        lastServerModelsError = null;
        serverModelsFetchedAt = now;
        return null;
    }

    private record ModelRow(String model, String displayName, String connectionId, String providerType,
                            String provider, String upstreamProvider, String source, List<String> reasoningEfforts) {
    }
}
