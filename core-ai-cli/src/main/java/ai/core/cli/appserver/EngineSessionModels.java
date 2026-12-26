package ai.core.cli.appserver;

import ai.core.agent.Agent;
import ai.core.cli.antigravity.AntigravityChats;
import ai.core.cli.config.LlmProviderStore;
import ai.core.llm.LLMProvider;
import ai.core.llm.LLMProviderType;
import ai.core.llm.LLMProviders;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Per-session model switches: applies a pick to the live agents and remembers it in the sidecar, so a
 * rebuilt session resumes with its own model instead of the global default.
 *
 * @author stephen
 */
class EngineSessionModels {
    private static final Logger LOGGER = LoggerFactory.getLogger(EngineSessionModels.class);

    private static void applyTo(Agent agent, LLMProvider provider, String model) {
        agent.setLlmProvider(provider);
        agent.setModel(model);
        var compression = agent.getCompression();
        if (compression != null) {
            compression.updateModel(provider, model);
        }
    }

    private final LLMProviders providers;
    private final LlmProviderStore providerStore;
    private final SessionModelStore store;

    EngineSessionModels(LLMProviders providers, Path sessionsDir) {
        this(providers, null, sessionsDir);
    }

    EngineSessionModels(LLMProviders providers, LlmProviderStore providerStore, Path sessionsDir) {
        this.providers = providers;
        this.providerStore = providerStore;
        this.store = new SessionModelStore(sessionsDir);
    }

    /** Legacy overload delegating to the connectionId-based implementation. */
    List<String> applyModel(List<EngineSession> targets, String model, LLMProviderType type, String sessionId) {
        var connectionId = type == LLMProviderType.LITELLM ? LLMProviders.SERVER_CONNECTION_ID : type.getName();
        return applyModel(targets, model, connectionId, sessionId);
    }

    /** Applies the pick to target agents; a sessionId makes it that session's remembered model. */
    List<String> applyModel(List<EngineSession> targets, String model, String connectionId, String sessionId) {
        var normalizedId = SessionModelStore.normalizeConnectionId(connectionId);
        var provider = normalizedId == null ? null : providers.getProviderById(normalizedId);
        if (provider == null) {
            throw RpcException.business("MODEL_UNAVAILABLE", "provider is not configured: " + connectionId);
        }
        if (sessionId != null) {
            for (var session : targets) {
                if (session.running()) {
                    throw RpcException.business("SESSION_BUSY", "cannot switch model while a turn is running");
                }
            }
            for (var session : targets) {
                applyTo(session.agent(), provider, model);
            }
            store.set(sessionId, model, normalizedId);
            return List.of(sessionId);
        }
        var applied = new ArrayList<String>();
        for (var session : targets) {
            if (session.running() || store.model(session.id()).isPresent()) {
                continue;
            }
            applyTo(session.agent(), provider, model);
            applied.add(session.id());
        }
        return List.copyOf(applied);
    }

    /** A session rebuilds with the model the user picked for it, when that pick's connection is configured. */
    void applyStored(String sessionId, Agent agent) {
        var stored = store.model(sessionId).orElse(null);
        if (stored == null) {
            return;
        }
        var resolved = resolveStoredConnection(stored);
        if (resolved == null) {
            LOGGER.warn("session {} keeps the default model: stored connection {} is not configured",
                    sessionId, stored.effectiveConnectionId());
            return;
        }
        applyTo(agent, resolved.provider(), stored.model);
    }

    /**
     * Resolves a stored sidecar entry following R3 precedence:
     * exact connectionId -> exact provider -> legacyAliases -> legacy enum type (with litellm -> server).
     */
    ResolvedConnection resolveStoredConnection(SessionModelStore.Entry stored) {
        if (stored == null) return null;
        var candidates = new ArrayList<String>(2);
        if (stored.connectionId != null && !stored.connectionId.isBlank()) {
            candidates.add(stored.connectionId.trim());
        }
        if (stored.provider != null && !stored.provider.isBlank()) {
            var trimmed = stored.provider.trim();
            if (candidates.stream().noneMatch(c -> c.equalsIgnoreCase(trimmed))) {
                candidates.add(trimmed);
            }
        }
        for (var candidate : candidates) {
            var exact = resolveExact(candidate);
            if (exact != null) return exact;
        }
        if (providerStore != null) {
            for (var candidate : candidates) {
                var byAlias = resolveByAlias(candidate);
                if (byAlias != null) return byAlias;
            }
        }
        for (var candidate : candidates) {
            var byEnum = resolveLegacyEnum(candidate);
            if (byEnum != null) return byEnum;
        }
        return null;
    }

    /** Whether the chat runs in Antigravity instead of core-ai's own agent. */
    boolean usesAntigravity(String sessionId) {
        var resolved = resolveStoredConnection(stored(sessionId));
        return resolved != null && AntigravityChats.isAntigravity(resolved.provider());
    }

    boolean isAntigravity(String connectionId) {
        return AntigravityChats.isAntigravity(providers.getProviderById(SessionModelStore.normalizeConnectionId(connectionId)));
    }

    RpcException agentFixed(String connectionId) {
        return RpcException.business("AGENT_FIXED", isAntigravity(connectionId)
                ? "This chat runs on another model. Start a new chat to use Antigravity."
                : "This chat runs in Antigravity. Start a new chat to use another model.");
    }

    /** Remembers the pick for a chat that is still to be built. */
    void pin(String sessionId, String connectionId, String model) {
        var id = SessionModelStore.normalizeConnectionId(connectionId);
        store.set(sessionId, model != null && !model.isBlank() ? model.trim() : providers.getProviderById(id).config.getModel(), id);
    }

    void pinInitialModel(EngineSession session, String sessionId, String requestedConnection, String requestedModel) {
        String targetConnectionId = resolveInitialConnectionId(session, requestedConnection);
        var provider = targetConnectionId == null
                ? session.agent().getLLMProvider()
                : providers.getProviderById(targetConnectionId);
        String model = requestedModel != null && !requestedModel.isBlank()
                ? requestedModel.trim()
                : initialModelFor(provider, session.agent());
        if (targetConnectionId != null && model != null && !model.isBlank()) {
            applyModel(List.of(session), model, targetConnectionId, sessionId);
        }
    }

    private String resolveInitialConnectionId(EngineSession session, String requestedConnection) {
        if (requestedConnection != null && !requestedConnection.isBlank()) {
            var entry = new SessionModelStore.Entry();
            entry.connectionId = requestedConnection;
            var resolved = resolveStoredConnection(entry);
            if (resolved == null) {
                throw RpcException.business("MODEL_UNAVAILABLE", "provider is not configured: " + requestedConnection);
            }
            return resolved.connectionId();
        }
        var liveId = providers.getProviderId(session.agent().getLLMProvider());
        return liveId == null ? null : SessionModelStore.normalizeConnectionId(liveId);
    }

    private String initialModelFor(LLMProvider provider, Agent agent) {
        if (provider != null && provider.config.getModel() != null) {
            return provider.config.getModel();
        }
        return agent.getModel();
    }

    private ResolvedConnection resolveByAlias(String candidate) {
        var byAlias = providerStore.profileByAlias(candidate);
        if (byAlias.isEmpty()) return null;
        var provider = providers.getProviderById(byAlias.get().id);
        return provider == null ? null : new ResolvedConnection(byAlias.get().id, provider);
    }

    private ResolvedConnection resolveExact(String candidate) {
        var normalized = SessionModelStore.normalizeConnectionId(candidate);
        if (normalized == null) return null;
        var provider = providers.getProviderById(normalized);
        if (provider == null) return null;
        var canonicalId = LLMProviders.SERVER_CONNECTION_ID.equals(normalized)
                ? LLMProviders.SERVER_CONNECTION_ID
                : providers.getProviderId(provider);
        return new ResolvedConnection(canonicalId != null ? canonicalId : normalized, provider);
    }

    private ResolvedConnection resolveLegacyEnum(String candidate) {
        try {
            var type = LLMProviderType.fromName(candidate);
            if (type == LLMProviderType.LITELLM) {
                var provider = providers.getProviderById(LLMProviders.SERVER_CONNECTION_ID);
                if (provider == null) provider = providers.getProvider(LLMProviderType.LITELLM);
                return provider == null ? null : new ResolvedConnection(LLMProviders.SERVER_CONNECTION_ID, provider);
            }
            var provider = providers.getProvider(type);
            if (provider == null) return null;
            var id = providers.getProviderId(provider);
            return new ResolvedConnection(id != null ? id : type.getName(), provider);
        } catch (IllegalArgumentException ignored) {
            return null;
        }
    }

    SessionModelStore.Entry stored(String sessionId) {
        return store.model(sessionId).orElse(null);
    }

    void remove(String sessionId) {
        store.remove(sessionId);
    }

    Set<String> ids() {
        return store.ids();
    }

    void retainOnly(Set<String> liveIds) {
        store.retainOnly(liveIds);
    }

    record ResolvedConnection(String connectionId, LLMProvider provider) {
    }
}
