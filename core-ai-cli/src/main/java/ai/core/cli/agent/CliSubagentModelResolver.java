package ai.core.cli.agent;

import ai.core.agent.subagent.SubagentModelResolver;
import ai.core.agent.subagent.SubagentModelUnavailableException;
import ai.core.bootstrap.PropertiesFileSource;
import ai.core.cli.config.LlmProviderStore;
import ai.core.cli.config.ModelRegistry;
import ai.core.llm.LLMProvider;
import ai.core.llm.LLMProviderType;
import ai.core.llm.LLMProviders;

import java.util.List;

/**
 * Resolves a subagent model against the same provider table the /model picker uses: named
 * connections first, then the local registry, then the LiteLLM gateway for server-only models.
 *
 * @author stephen
 */
public class CliSubagentModelResolver implements SubagentModelResolver {
    public static CliSubagentModelResolver create(PropertiesFileSource props, LLMProviders providers) {
        return new CliSubagentModelResolver(new ModelRegistry(providers, props), providers);
    }

    public static CliSubagentModelResolver create(PropertiesFileSource props, LLMProviders providers,
                                                  LlmProviderStore store) {
        return new CliSubagentModelResolver(new ModelRegistry(providers, props, store), providers);
    }

    private final ModelRegistry modelRegistry;
    private final LLMProviders providers;

    public CliSubagentModelResolver(ModelRegistry modelRegistry, LLMProviders providers) {
        this.modelRegistry = modelRegistry;
        this.providers = providers;
    }

    @Override
    public ResolvedModel resolve(String model, String preferredProvider) {
        var preferred = resolvePreferred(preferredProvider);
        if (preferred != null && canServe(preferred, model)) {
            return new ResolvedModel(model, preferred.provider(), preferred.connectionId());
        }

        var connectionId = modelRegistry.getConnectionId(model);
        if (connectionId != null) {
            var provider = providers.getProviderById(connectionId);
            if (provider == null) {
                throw new SubagentModelUnavailableException(
                        SubagentModelUnavailableException.Reason.PROVIDER_UNAVAILABLE, model, connectionId);
            }
            var resolvedId = providers.getProviderId(provider);
            return new ResolvedModel(model, provider, resolvedId != null ? resolvedId : connectionId);
        }

        var gateway = providers.getProviderById(LLMProviders.SERVER_CONNECTION_ID);
        if (gateway == null) {
            gateway = providers.getProvider(LLMProviderType.LITELLM);
        }
        if (gateway != null) {
            var gatewayId = providers.getProviderId(gateway);
            return new ResolvedModel(model, gateway, gatewayId != null ? gatewayId : LLMProviderType.LITELLM.getName());
        }

        throw new SubagentModelUnavailableException(
                SubagentModelUnavailableException.Reason.UNKNOWN_MODEL, model);
    }

    @Override
    public List<String> availableModels() {
        return modelRegistry.getAllModels();
    }

    private NamedProvider resolvePreferred(String name) {
        if (name == null || name.isBlank()) return null;
        var trimmed = name.trim();
        var byId = providers.getProviderById(trimmed);
        if (byId != null) {
            var id = providers.getProviderId(byId);
            return new NamedProvider(id != null ? id : trimmed, byId);
        }
        try {
            var type = LLMProviderType.fromName(trimmed);
            var byType = providers.getProvider(type);
            if (byType != null) {
                var id = providers.getProviderId(byType);
                return new NamedProvider(id != null ? id : type.getName(), byType);
            }
        } catch (IllegalArgumentException ignored) {
            // unknown preferred provider
        }
        return null;
    }

    private boolean canServe(NamedProvider target, String model) {
        if (isGateway(target)) return true;
        return modelRegistry.hasModelForConnection(target.connectionId(), model);
    }

    private boolean isGateway(NamedProvider target) {
        if (LLMProviders.SERVER_CONNECTION_ID.equalsIgnoreCase(target.connectionId())
                || LLMProviderType.LITELLM.getName().equalsIgnoreCase(target.connectionId())) {
            return true;
        }
        return providers.getProviderType(target.provider()) == LLMProviderType.LITELLM;
    }

    private record NamedProvider(String connectionId, LLMProvider provider) {
    }
}
