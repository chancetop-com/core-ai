package ai.core.cli.appserver;

import ai.core.cli.agent.AgentSessionRunnerHelper;
import ai.core.cli.config.LlmProviderProfile;
import ai.core.cli.config.LlmProviderStore;
import ai.core.llm.LLMProviderType;
import ai.core.llm.LLMProviders;
import ai.core.llm.domain.ReasoningEffort;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.nio.file.Path;
import java.util.Locale;
import java.util.function.BiFunction;
import java.util.function.Function;

/**
 * Handles {@code thinking/get} and {@code thinking/set}: direct profiles persist their reasoning
 * effort in {@code llm-providers.json}, while the server connection continues reading and writing
 * {@code litellm.request.extra_body} in {@code agent.properties}.
 *
 * @author stephen
 */
final class ThinkingSettingsApi {
    private static String agentPropertiesPrefix(String connId) {
        if (connId == null) return "llm";
        return LLMProviders.SERVER_CONNECTION_ID.equalsIgnoreCase(connId)
                ? LLMProviderType.LITELLM.getName()
                : connId;
    }

    private final LLMProviders providers;
    private final LlmProviderStore providerStore;
    private final Path agentPropertiesFile;
    private final BiFunction<String, Boolean, String> sessionConnectionResolver;
    private final Function<Boolean, String> defaultConnectionResolver;

    ThinkingSettingsApi(LLMProviders providers, LlmProviderStore providerStore, Path agentPropertiesFile,
                        BiFunction<String, Boolean, String> sessionConnectionResolver,
                        Function<Boolean, String> defaultConnectionResolver) {
        this.providers = providers;
        this.providerStore = providerStore;
        this.agentPropertiesFile = agentPropertiesFile;
        this.sessionConnectionResolver = sessionConnectionResolver;
        this.defaultConnectionResolver = defaultConnectionResolver;
    }

    ObjectNode get(ObjectNode params, boolean signedIn) {
        var connId = resolveConnectionId(params, signedIn);
        var profile = directProfile(connId);
        var node = Params.object();
        if (profile != null) {
            var effort = profile.reasoningEffort;
            node.put("level", effort == null || effort.isBlank() ? "off" : effort.toLowerCase(Locale.ROOT));
            node.put("connectionId", profile.id);
            node.put("provider", profile.id);
            return node;
        }
        var prefix = agentPropertiesPrefix(connId);
        var effort = AgentSessionRunnerHelper.loadReasoningEffortFromExtraBody(agentPropertiesFile, prefix, true);
        node.put("level", effort == null ? "off" : effort.name().toLowerCase(Locale.ROOT));
        node.put("connectionId", connId != null ? connId : prefix);
        node.put("provider", prefix);
        return node;
    }

    ObjectNode set(ObjectNode params, boolean signedIn) {
        var level = Params.requiredText(params, "level").trim().toLowerCase(Locale.ROOT);
        var connId = resolveConnectionId(params, signedIn);
        var profile = directProfile(connId);
        if (profile != null) {
            return applyDirectThinking(profile, level);
        }
        ReasoningEffort effort = "off".equals(level) ? null : AgentSessionRunnerHelper.parseLevel(level);
        if (effort == null && !"off".equals(level)) {
            throw RpcException.invalidParams("invalid level: " + level + " (use none, low, high, max or off)");
        }
        var prefix = agentPropertiesPrefix(connId);
        var internal = effort == null ? null : effort.name().toLowerCase(Locale.ROOT);
        var error = AgentSessionRunnerHelper.persistReasoningEffortToExtraBody(agentPropertiesFile, prefix, internal);
        if (error != null) throw RpcException.business("CONFIG_WRITE_FAILED", error);
        var node = Params.object();
        node.put("level", effort == null ? "off" : internal);
        node.put("connectionId", connId != null ? connId : prefix);
        node.put("provider", prefix);
        node.put("restartRequired", true);
        return node;
    }

    private LlmProviderProfile directProfile(String connId) {
        if (connId == null || LLMProviders.SERVER_CONNECTION_ID.equalsIgnoreCase(connId)) return null;
        return providerStore.resolveProfile(connId).orElse(null);
    }

    private ObjectNode applyDirectThinking(LlmProviderProfile profile, String level) {
        String persisted;
        if ("off".equals(level)) {
            persisted = providerStore.updateReasoningEffort(profile.id, null);
        } else {
            var validated = validateDirectEffort(profile, level);
            try {
                persisted = providerStore.updateReasoningEffort(profile.id, validated);
            } catch (IllegalArgumentException e) {
                throw RpcException.invalidParams(e.getMessage(), e);
            }
        }
        var node = Params.object();
        node.put("level", persisted == null ? "off" : persisted);
        node.put("connectionId", profile.id);
        node.put("provider", profile.id);
        node.put("restartRequired", true);
        return node;
    }

    private String validateDirectEffort(LlmProviderProfile profile, String level) {
        if (!profile.reasoningLevels.isEmpty()) {
            for (var allowed : profile.reasoningLevels) {
                if (allowed != null && allowed.equalsIgnoreCase(level)) {
                    return allowed.trim().toLowerCase(Locale.ROOT);
                }
            }
            throw RpcException.invalidParams("level " + level + " is not supported by " + profile.labelOrType()
                    + " (use " + String.join(", ", profile.reasoningLevels) + " or off)");
        }
        var effort = AgentSessionRunnerHelper.parseLevel(level);
        if (effort == null) {
            throw RpcException.invalidParams("invalid level: " + level + " (use none, low, high, max or off)");
        }
        return effort.name().toLowerCase(Locale.ROOT);
    }

    private String resolveConnectionId(ObjectNode params, boolean signedIn) {
        var explicitConn = Params.optionalText(params, "connectionId");
        if (explicitConn != null && !explicitConn.isBlank()) {
            var resolved = resolveTarget(explicitConn.trim());
            if (resolved != null) return resolved;
        }
        var explicitProvider = Params.optionalText(params, "provider");
        if (explicitProvider != null && !explicitProvider.isBlank()) {
            var resolved = resolveTarget(explicitProvider.trim());
            if (resolved != null) return resolved;
        }
        var sessionId = Params.optionalText(params, "sessionId");
        if (sessionId != null) {
            var sessionConn = sessionConnectionResolver.apply(sessionId, signedIn);
            if (sessionConn != null) return sessionConn;
        }
        return defaultConnectionResolver.apply(signedIn);
    }

    private String resolveTarget(String candidate) {
        var normalized = SessionModelStore.normalizeConnectionId(candidate);
        if (LLMProviders.SERVER_CONNECTION_ID.equals(normalized)) {
            return providers.getProviderById(LLMProviders.SERVER_CONNECTION_ID) != null
                    ? LLMProviders.SERVER_CONNECTION_ID
                    : null;
        }
        var profile = providerStore.resolveProfile(candidate);
        if (profile.isPresent()) return profile.get().id;
        var provider = providers.getProviderById(normalized);
        if (provider != null) {
            var id = providers.getProviderId(provider);
            return id != null ? id : normalized;
        }
        return resolveEnumTarget(candidate);
    }

    private String resolveEnumTarget(String candidate) {
        try {
            var type = LLMProviderType.fromName(candidate);
            if (providers.getProvider(type) != null) {
                return type == LLMProviderType.LITELLM ? LLMProviders.SERVER_CONNECTION_ID : type.getName();
            }
        } catch (IllegalArgumentException ignored) {
            // fall through to session / default
        }
        return null;
    }
}
