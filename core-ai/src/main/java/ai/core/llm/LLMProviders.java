package ai.core.llm;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * @author stephen
 */
public class LLMProviders {
    public static final String SERVER_CONNECTION_ID = "server";

    public static String getProviderDefaultChatModel(LLMProviderType type) {
        return switch (type) {
            case AZURE_INFERENCE -> "gpt-5-mini";
            case DEEPSEEK -> "deepseek-chat";
            case OPENROUTER -> "minimax/minimax-m2.7";
            default -> "gpt-4o";
        };
    }

    private static String normalizeId(String connectionId) {
        if (connectionId == null) return null;
        var trimmed = connectionId.trim();
        return trimmed.isEmpty() ? null : trimmed.toLowerCase(Locale.ROOT);
    }

    Map<LLMProviderType, LLMProvider> providers = new EnumMap<>(LLMProviderType.class);
    Map<String, LLMProvider> providersById = new LinkedHashMap<>();
    Map<String, LLMProviderType> providerTypesById = new LinkedHashMap<>();
    Map<LLMProvider, String> providerIds = new IdentityHashMap<>();
    LLMProviderType defaultProviderType;
    String defaultProviderId;

    public void addProvider(LLMProviderType type, LLMProvider provider) {
        if (type == null || provider == null) return;
        addProvider(type.getName(), type, provider);
    }

    public void addProvider(String connectionId, LLMProvider provider) {
        addProvider(connectionId, null, provider);
    }

    public void addProvider(String connectionId, LLMProviderType type, LLMProvider provider) {
        if (provider == null) return;
        var id = normalizeId(connectionId);
        if (id == null) {
            if (type != null) {
                providers.put(type, provider);
            }
            return;
        }
        var previousId = providerIds.get(provider);
        if (previousId != null && !previousId.equals(id) && provider.equals(providersById.get(previousId))) {
            providersById.remove(previousId);
            providerTypesById.remove(previousId);
        }
        var replaced = providersById.put(id, provider);
        if (replaced != null && !provider.equals(replaced) && id.equals(providerIds.get(replaced))) {
            providerIds.remove(replaced);
        }
        providerIds.put(provider, id);
        if (type != null) {
            providerTypesById.put(id, type);
            providers.put(type, provider);
        } else {
            providerTypesById.remove(id);
        }
    }

    public LLMProvider getProvider() {
        if (isEmpty()) {
            throw new IllegalStateException("No LLM providers configured");
        }
        if (defaultProviderId != null) {
            var provider = getProviderById(defaultProviderId);
            if (provider != null) return provider;
        }
        if (defaultProviderType != null) {
            var provider = getProvider(defaultProviderType);
            if (provider != null) return provider;
        }
        if (!providersById.isEmpty()) {
            return providersById.values().iterator().next();
        }
        return providers.get(getProviderDefaultModel());
    }

    public LLMProvider getProvider(LLMProviderType type) {
        if (type == null) return null;
        var named = providersById.get(type.getName());
        if (named != null) {
            return named;
        }
        if (type == LLMProviderType.LITELLM) {
            var server = providersById.get(SERVER_CONNECTION_ID);
            if (server != null) return server;
        }
        return providers.get(type);
    }

    public LLMProvider getProviderById(String connectionId) {
        var id = normalizeId(connectionId);
        if (id == null) return null;
        var direct = providersById.get(id);
        if (direct != null) return direct;
        if (SERVER_CONNECTION_ID.equals(id)) {
            var litellm = providersById.get(LLMProviderType.LITELLM.getName());
            return litellm != null ? litellm : providers.get(LLMProviderType.LITELLM);
        }
        if (LLMProviderType.LITELLM.getName().equals(id)) {
            var server = providersById.get(SERVER_CONNECTION_ID);
            return server != null ? server : providers.get(LLMProviderType.LITELLM);
        }
        return null;
    }

    public String getProviderId(LLMProvider provider) {
        if (provider == null) return null;
        var id = providerIds.get(provider);
        if (id != null) return id;
        for (var entry : providersById.entrySet()) {
            if (entry.getValue().equals(provider)) return entry.getKey();
        }
        var type = getProviderType(provider);
        return type != null ? type.getName() : null;
    }

    public LLMProviderType getProviderTypeById(String connectionId) {
        var id = normalizeId(connectionId);
        if (id == null) return null;
        var type = providerTypesById.get(id);
        if (type != null) return type;
        if (SERVER_CONNECTION_ID.equals(id) || LLMProviderType.LITELLM.getName().equals(id)) {
            return getProviderById(id) != null ? LLMProviderType.LITELLM : null;
        }
        return null;
    }

    public List<String> getProviderIds() {
        return List.copyOf(providersById.keySet());
    }

    public List<LLMProvider> getAllProviders() {
        var seen = new IdentityHashMap<LLMProvider, Boolean>();
        var all = new ArrayList<LLMProvider>();
        for (var provider : providersById.values()) {
            if (provider != null && seen.put(provider, Boolean.TRUE) == null) {
                all.add(provider);
            }
        }
        for (var provider : providers.values()) {
            if (provider != null && seen.put(provider, Boolean.TRUE) == null) {
                all.add(provider);
            }
        }
        return List.copyOf(all);
    }

    public boolean isEmpty() {
        return providers.isEmpty() && providersById.isEmpty();
    }

    public LLMProviderType getProviderDefaultModel() {
        if (providers.isEmpty()) {
            throw new IllegalStateException("No LLM providers configured");
        }
        return providers.keySet().iterator().next();
    }

    public LLMProvider getProviderByName(String name) {
        var byId = getProviderById(name);
        if (byId != null) return byId;
        return getProvider(LLMProviderType.fromName(name));
    }

    public List<LLMProviderType> getProviderTypes() {
        return List.copyOf(providers.keySet());
    }

    public LLMProviderType getProviderType(LLMProvider provider) {
        if (provider == null) return null;
        var id = providerIds.get(provider);
        if (id != null) {
            var type = providerTypesById.get(id);
            if (type != null) return type;
        }
        for (var entry : providers.entrySet()) {
            if (entry.getValue().equals(provider)) return entry.getKey();
        }
        return null;
    }

    public LLMProvider getDefaultProvider() {
        if (defaultProviderId != null) {
            var provider = getProviderById(defaultProviderId);
            if (provider != null) return provider;
        }
        if (defaultProviderType != null) {
            return getProvider(defaultProviderType);
        }
        return getProvider();
    }

    public void setDefaultProvider(LLMProviderType type) {
        this.defaultProviderType = type;
        if (type == null) {
            this.defaultProviderId = null;
        } else {
            var provider = getProvider(type);
            var id = provider != null ? getProviderId(provider) : null;
            this.defaultProviderId = id != null ? id : type.getName();
        }
    }

    public void setDefaultProviderId(String connectionId) {
        var normalized = normalizeId(connectionId);
        this.defaultProviderId = normalized;
        if (normalized == null) {
            this.defaultProviderType = null;
        } else {
            var type = getProviderTypeById(normalized);
            if (type == null && (SERVER_CONNECTION_ID.equals(normalized) || LLMProviderType.LITELLM.getName().equals(normalized))) {
                type = LLMProviderType.LITELLM;
            }
            this.defaultProviderType = type;
        }
    }

    public String getDefaultProviderId() {
        return defaultProviderId;
    }
}
