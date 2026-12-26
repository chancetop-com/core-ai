package ai.core.cli.config;

import ai.core.bootstrap.PropertySource;
import ai.core.llm.LLMProviderType;
import ai.core.llm.LLMProviders;

import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Registry of available models across all configured connections and providers.
 * Supports the same model name in different connections.
 * Safe for concurrent reads; mutations are serialized.
 *
 * @author xander
 */
public class ModelRegistry {

    private static String normalizeConnectionId(String connectionId) {
        if (connectionId == null || connectionId.isBlank()) return null;
        return connectionId.trim().toLowerCase(Locale.ROOT);
    }

    private final List<ModelEntry> entries = new CopyOnWriteArrayList<>();

    public ModelRegistry(LLMProviders providers, PropertySource props) {
        this(providers, props, null);
    }

    public ModelRegistry(LLMProviders providers, PropertySource props, LlmProviderStore store) {
        var profileIds = new HashSet<String>();
        if (store != null) {
            for (var profile : store.profiles()) {
                if (profile == null || profile.id == null || profile.id.isBlank()) continue;
                var connectionId = normalizeConnectionId(profile.id);
                if (providers.getProviderById(connectionId) == null) continue;
                profileIds.add(connectionId);
                if (profile.runsOwnAgent()) continue;
                var type = profile.providerTypeOrNull();
                var label = profile.labelOrType();
                for (var model : profile.models) {
                    if (model != null && !model.isBlank()) {
                        appendIfAbsent(model.trim(), type, connectionId, label);
                    }
                }
                var defaultModel = profile.effectiveDefaultModel();
                if (defaultModel != null && !defaultModel.isBlank()) {
                    appendIfAbsent(defaultModel.trim(), type, connectionId, label);
                }
            }
        }
        for (var connectionId : providers.getProviderIds()) {
            var normalizedId = normalizeConnectionId(connectionId);
            if (normalizedId == null || profileIds.contains(normalizedId)) continue;
            var type = providers.getProviderTypeById(normalizedId);
            var prefix = type != null ? type.getName() : normalizedId;
            if (props != null) {
                props.property(prefix + ".models").ifPresent(models -> {
                    for (String m : models.split(",")) {
                        String trimmed = m.trim();
                        if (!trimmed.isEmpty()) {
                            appendIfAbsent(trimmed, type, normalizedId, prefix);
                        }
                    }
                });
            }
            var provider = providers.getProviderById(normalizedId);
            if (provider != null && provider.config.getModel() != null && !provider.config.getModel().isBlank()) {
                appendIfAbsent(provider.config.getModel().trim(), type, normalizedId, prefix);
            }
        }
    }

    public List<ModelEntry> getAllEntries() {
        return List.copyOf(entries);
    }

    public List<String> getAllModels() {
        return entries.stream().map(ModelEntry::model).distinct().toList();
    }

    public String getConnectionId(String model) {
        if (model == null || model.isBlank()) return null;
        for (var entry : entries) {
            if (entry.model.equals(model)) {
                return entry.effectiveConnectionId();
            }
        }
        return null;
    }

    public boolean hasModelForConnection(String connectionId, String model) {
        var target = normalizeConnectionId(connectionId);
        if (target == null || model == null || model.isBlank()) return false;
        for (var entry : entries) {
            if (entry.model.equals(model) && target.equals(normalizeConnectionId(entry.effectiveConnectionId()))) {
                return true;
            }
        }
        return false;
    }

    public LLMProviderType getProviderType(String model) {
        for (var entry : entries) {
            if (entry.model.equals(model) && entry.providerType != null) return entry.providerType;
        }
        return null;
    }

    /** A provider-qualified lookup: direct models are allowed even when they are missing from the catalog. */
    public LLMProviderType getProviderType(String model, String provider) {
        if (provider == null || provider.isBlank()) return getProviderType(model);
        try {
            return LLMProviderType.fromName(provider);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    public void addModel(String model, LLMProviderType type) {
        String connectionId = null;
        if (type != null) {
            connectionId = type == LLMProviderType.LITELLM ? LLMProviders.SERVER_CONNECTION_ID : type.getName();
        }
        appendIfAbsent(model, type, connectionId, type == null ? null : type.getName());
    }

    public void addModel(String model, LLMProviderType type, String connectionId, String label) {
        appendIfAbsent(model, type, normalizeConnectionId(connectionId), label);
    }

    public boolean removeModel(String model, LLMProviderType type) {
        return entries.removeIf(e -> e.providerType == type && e.model.equals(model));
    }

    public boolean removeModel(String model, String connectionId) {
        var target = normalizeConnectionId(connectionId);
        return entries.removeIf(e -> target != null
                && target.equals(normalizeConnectionId(e.effectiveConnectionId()))
                && e.model.equals(model));
    }

    private void appendIfAbsent(String model, LLMProviderType type, String connectionId, String label) {
        if (model == null || model.isBlank()) return;
        String effectiveId = resolveEffectiveId(connectionId, type);
        synchronized (this) {
            boolean exists = entries.stream().anyMatch(e -> e.model.equals(model)
                    && matchesConnection(e, effectiveId, type));
            if (!exists) {
                entries.add(new ModelEntry(model, type, effectiveId, label != null ? label : effectiveId));
            }
        }
    }

    private String resolveEffectiveId(String connectionId, LLMProviderType type) {
        if (connectionId != null) return connectionId;
        return type == null ? null : type.getName();
    }

    private boolean matchesConnection(ModelEntry entry, String effectiveId, LLMProviderType type) {
        if (effectiveId != null) return effectiveId.equalsIgnoreCase(entry.effectiveConnectionId());
        return entry.providerType == type;
    }

    public record ModelEntry(String model, LLMProviderType providerType, String connectionId, String label) {
        public ModelEntry(String model, LLMProviderType providerType) {
            this(model, providerType,
                    providerType == null ? null : providerType.getName(),
                    providerType == null ? null : providerType.getName());
        }

        public String effectiveConnectionId() {
            if (connectionId != null && !connectionId.isBlank()) return connectionId;
            return providerType == null ? null : providerType.getName();
        }

        public String effectiveLabel() {
            if (label != null && !label.isBlank()) return label;
            return effectiveConnectionId();
        }
    }
}
