package ai.core.cli.config;

import ai.core.bootstrap.BootstrapResult;
import ai.core.bootstrap.LLMProviderFactory;
import ai.core.bootstrap.PropertySource;
import ai.core.cli.auth.AuthConfig;
import ai.core.cli.auth.ChatGptPlanSignIn;
import ai.core.cli.utils.PathUtils;
import ai.core.llm.LLMProvider;
import ai.core.llm.LLMProviderConfig;
import ai.core.llm.LLMProviderType;
import ai.core.llm.LLMProviders;
import ai.core.llm.providers.ChatGptPlanProvider;
import ai.core.llm.providers.LiteLLMProvider;
import ai.core.telemetry.LLMTracer;

import java.net.InetSocketAddress;

/**
 * Applies the user-level provider store on top of the legacy properties-based bootstrap. Direct
 * profiles are registered by connection id ({@link LlmProviderProfile#id}); legacy
 * {@code <type>.api.key} remains the fallback when no profile exists.
 *
 * @author stephen
 */
public final class ProviderWiring {
    public static final String SERVER_CONNECTION_ID = LLMProviders.SERVER_CONNECTION_ID;

    public static void apply(LlmProviderStore store, BootstrapResult result, PropertySource props) {
        if (result.liteLLMProvider != null && signedIn()) {
            result.llmProviders.addProvider(SERVER_CONNECTION_ID, LLMProviderType.LITELLM, result.liteLLMProvider);
        }
        applyProfiles(store, result.llmProviders, props, result.llmTracer);
        if (result.liteLLMProvider != null && store.serverModel() != null && !store.serverModel().isBlank()) {
            result.liteLLMProvider.config.setModel(store.serverModel().trim());
        }
        refreshAliases(result);
    }

    public static void applyProfiles(LlmProviderStore store, LLMProviders providers, PropertySource props,
                                     LLMTracer tracer) {
        for (var profile : store.profiles()) {
            if (profile == null || !profile.hasEndpoint() || profile.runsOwnAgent()) continue;
            var type = profile.providerTypeOrNull();
            var base = LLMProviderFactory.baseConfig(props);
            base.removeReasoningEffort();
            var prefix = profile.legacyPropertyPrefix();
            var config = prefix != null
                    ? LLMProviderFactory.providerConfig(props, base, prefix)
                    : new LLMProviderConfig(base);
            if (profile.reasoningEffort != null && !profile.reasoningEffort.isBlank()
                    && !"off".equalsIgnoreCase(profile.reasoningEffort.trim())) {
                config.setReasoningEffort(profile.wireEffort(profile.reasoningEffort.trim()));
            } else {
                config.removeReasoningEffort();
            }
            config.setModel(profileModel(profile, props));
            config.setMultiModalModel(null);
            var provider = createProvider(profile, config);
            if (tracer != null) provider.setTracer(tracer);
            providers.addProvider(profile.id, type, provider);
        }
        ModelThinking.apply(store, providers);
    }

    /** The desktop app passes on the system's HTTP proxy as {@code host:port}. */
    static InetSocketAddress openAiProxy(String address) {
        int colon = address == null ? -1 : address.lastIndexOf(':');
        if (colon <= 0) return null;
        try {
            return InetSocketAddress.createUnresolved(address.substring(0, colon), Integer.parseInt(address.substring(colon + 1)));
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static LiteLLMProvider createProvider(LlmProviderProfile profile, LLMProviderConfig config) {
        if (profile.usesChatGptPlan()) {
            var proxy = openAiProxy(System.getenv("CORE_AI_OPENAI_PROXY"));
            return new ChatGptPlanProvider(config, profile.baseUrl.trim(), new ChatGptPlanSignIn(PathUtils.CHATGPT_PLAN, proxy), proxy);
        }
        return new LiteLLMProvider(config, profile.baseUrl.trim(), profile.apiKey == null ? "" : profile.apiKey);
    }

    private static String profileModel(LlmProviderProfile profile, PropertySource props) {
        if (profile.defaultModel != null && !profile.defaultModel.isBlank()) return profile.defaultModel.trim();
        if (profile.models != null) {
            for (var model : profile.models) {
                if (model != null && !model.isBlank()) return model.trim();
            }
        }
        var prefix = profile.legacyPropertyPrefix();
        if (prefix != null && props != null) {
            var configured = props.property(prefix + ".model").orElse(null);
            if (configured != null && !configured.isBlank()) return configured.trim();
        }
        return profile.effectiveDefaultModel();
    }

    public static void applyDefault(LlmProviderStore store, LLMProviders providers, PropertySource props) {
        applyDefault(store, providers, props, signedIn());
    }

    public static void applyDefault(LlmProviderStore store, LLMProviders providers, PropertySource props,
                                    boolean signedIn) {
        var connectionId = resolveDefaultConnection(store, providers, props, signedIn);
        if (connectionId != null && providers.getProviderById(connectionId) != null) {
            providers.setDefaultProviderId(connectionId);
        }
    }

    /**
     * Authoritative default connection resolution:
     * {@code store.default} -> legacy {@code active.provider} -> first direct profile -> signed-in
     * {@code server} -> first registered connection. A connection with its own agent is the default only when there is
     * no other: memory, subagents and the like need a model.
     */
    public static String resolveDefaultConnection(LlmProviderStore store, LLMProviders providers,
                                                  PropertySource props, boolean signedIn) {
        var configured = configuredConnection(store, providers, store.defaultConnection(), signedIn);
        if (configured != null) return configured;
        var legacy = legacyConnection(store, props, providers, signedIn);
        if (legacy != null) return legacy;
        for (var profile : store.profiles()) {
            if (profile != null && profile.id != null && !profile.id.isBlank() && !profile.runsOwnAgent()
                    && providers.getProviderById(profile.id) != null) {
                return profile.id;
            }
        }
        if (signedIn && hasServerProvider(providers)) return SERVER_CONNECTION_ID;
        return providers.getProviderIds().stream().findFirst().orElse(null);
    }

    public static LLMProviderType resolveDefaultType(LlmProviderStore store, LLMProviders providers,
                                                     PropertySource props, boolean signedIn) {
        var connectionId = resolveDefaultConnection(store, providers, props, signedIn);
        if (connectionId == null) return null;
        if (SERVER_CONNECTION_ID.equalsIgnoreCase(connectionId)) return LLMProviderType.LITELLM;
        var mapped = providers.getProviderTypeById(connectionId);
        if (mapped != null) return mapped;
        try {
            return LLMProviderType.fromName(connectionId);
        } catch (IllegalArgumentException ignored) {
            return null;
        }
    }

    private static String configuredConnection(LlmProviderStore store, LLMProviders providers,
                                               String configured, boolean signedIn) {
        if (configured == null || configured.isBlank()) return null;
        var target = configured.trim();
        if (SERVER_CONNECTION_ID.equalsIgnoreCase(target)) {
            return signedIn && hasServerProvider(providers) ? SERVER_CONNECTION_ID : null;
        }
        var profile = store.resolveProfile(target);
        if (profile.isEmpty() || profile.get().runsOwnAgent()) return null;
        return providers.getProviderById(profile.get().id) != null ? profile.get().id : null;
    }

    private static String legacyConnection(LlmProviderStore store, PropertySource props,
                                           LLMProviders providers, boolean signedIn) {
        if (props == null) return null;
        var legacy = props.property("active.provider").orElse(null);
        if (legacy == null || legacy.isBlank()) return null;
        var target = legacy.trim();
        if (SERVER_CONNECTION_ID.equalsIgnoreCase(target)) {
            return signedIn && hasServerProvider(providers) ? SERVER_CONNECTION_ID : null;
        }
        if (LLMProviderType.LITELLM.getName().equalsIgnoreCase(target)) {
            if (signedIn && hasServerProvider(providers)) return SERVER_CONNECTION_ID;
            var litellm = providers.getProvider(LLMProviderType.LITELLM);
            return litellm != null ? providers.getProviderId(litellm) : null;
        }
        var exact = providers.getProviderById(target);
        if (exact != null) return providers.getProviderId(exact);
        var profile = store.resolveProfile(target);
        if (profile.isPresent() && providers.getProviderById(profile.get().id) != null) {
            return profile.get().id;
        }
        try {
            var type = LLMProviderType.fromName(target);
            var provider = providers.getProvider(type);
            return provider != null ? providers.getProviderId(provider) : null;
        } catch (IllegalArgumentException ignored) {
            return null;
        }
    }

    private static boolean hasServerProvider(LLMProviders providers) {
        return providers.getProviderById(SERVER_CONNECTION_ID) != null
                || providers.getProvider(LLMProviderType.LITELLM) != null;
    }

    public static boolean signedIn() {
        var auth = AuthConfig.load();
        return auth != null && auth.apiKey() != null;
    }

    private static void refreshAliases(BootstrapResult result) {
        if (result == null || result.llmProviders == null) return;
        result.deepSeekProvider = asLiteLLM(result.llmProviders.getProvider(LLMProviderType.DEEPSEEK));
        result.openAIProvider = asLiteLLM(result.llmProviders.getProvider(LLMProviderType.OPENAI));
        result.openRouterProvider = asLiteLLM(result.llmProviders.getProvider(LLMProviderType.OPENROUTER));
    }

    private static LiteLLMProvider asLiteLLM(LLMProvider provider) {
        return provider instanceof LiteLLMProvider lite ? lite : null;
    }

    private ProviderWiring() {
    }
}
