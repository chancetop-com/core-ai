package ai.core.cli.config;

import ai.core.llm.LLMProviderType;
import ai.core.llm.LLMProviders;

import java.net.URI;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * A user-configured OpenAI-compatible direct provider connection. In v2, {@link #id} is the primary
 * connection identity (slug) decoupled from {@link LLMProviderType} and from the optional creation
 * {@link #preset}.
 *
 * @author stephen
 */
public class LlmProviderProfile {
    public static final String PROTOCOL_OPENAI_COMPATIBLE = "openai-compatible";
    /** Runs on the user's ChatGPT plan; the sign-in is kept in its own file instead of {@link #apiKey}. */
    public static final String PROTOCOL_CHATGPT_PLAN = "chatgpt-plan";
    /** Chats run in the user's Antigravity CLI, which is an agent of its own and not a source of model answers. */
    public static final String PROTOCOL_ANTIGRAVITY = "antigravity";
    private static final String DEFAULT_CHAT_MODEL = "gpt-4o";

    public static LlmProviderProfile preset(LLMProviderType type) {
        if (type == null) return null;
        return switch (type) {
            case DEEPSEEK, OPENROUTER, OPENAI -> preset(type.getName());
            default -> null;
        };
    }

    public static LlmProviderProfile preset(String presetName) {
        if (presetName == null || presetName.isBlank()) return null;
        var key = presetName.trim().toLowerCase(Locale.ROOT);
        return switch (key) {
            case "deepseek" -> createDeepSeekPreset();
            case "minimax" -> createBasicPreset("minimax", null, "MiniMax", "https://api.minimax.cn/v1", null);
            case "openrouter" -> createBasicPreset("openrouter", LLMProviderType.OPENROUTER.getName(), "OpenRouter",
                    "https://openrouter.ai/api/v1", LLMProviders.getProviderDefaultChatModel(LLMProviderType.OPENROUTER));
            case "openai" -> createBasicPreset("openai", LLMProviderType.OPENAI.getName(), "OpenAI-compatible",
                    "https://api.openai.com/v1", LLMProviders.getProviderDefaultChatModel(LLMProviderType.OPENAI));
            case "custom" -> createBasicPreset("custom", null, "Custom OpenAI-compatible", "", null);
            default -> null;
        };
    }

    private static LlmProviderProfile createDeepSeekPreset() {
        var profile = createBasicPreset("deepseek", LLMProviderType.DEEPSEEK.getName(), "DeepSeek",
                "https://api.deepseek.com/v1", "deepseek-chat");
        profile.models = new ArrayList<>(List.of("deepseek-chat", "deepseek-reasoner"));
        profile.reasoningLevels = new ArrayList<>(List.of("low", "high", "max"));
        profile.reasoningEffortMap = new LinkedHashMap<>(Map.of("low", "low", "high", "high", "max", "xhigh"));
        return profile;
    }

    private static LlmProviderProfile createBasicPreset(String key, String type, String label,
                                                        String baseUrl, String defaultModel) {
        var profile = new LlmProviderProfile();
        profile.id = key;
        profile.protocol = PROTOCOL_OPENAI_COMPATIBLE;
        profile.preset = key;
        profile.type = type;
        profile.label = label;
        profile.baseUrl = baseUrl;
        profile.models = new ArrayList<>();
        profile.defaultModel = defaultModel;
        return profile;
    }

    public static String extractHost(String url) {
        if (url == null || url.isBlank()) return null;
        try {
            var uri = URI.create(url.trim());
            var host = uri.getHost();
            if (host == null || host.isBlank()) return url.trim();
            int port = uri.getPort();
            boolean httpDefault = port == 80 && "http".equalsIgnoreCase(uri.getScheme());
            boolean httpsDefault = port == 443 && "https".equalsIgnoreCase(uri.getScheme());
            return port < 0 || httpDefault || httpsDefault ? host : host + ":" + port;
        } catch (IllegalArgumentException e) {
            return url.trim();
        }
    }

    public String id;
    public String protocol;
    public String preset;
    public String type;
    public String label;
    public String baseUrl;
    public String apiKey;
    public List<String> models = new ArrayList<>();
    public String defaultModel;
    public List<String> reasoningLevels = new ArrayList<>();
    /** Only for models that differ from {@link #reasoningLevels}. */
    public Map<String, List<String>> modelReasoningLevels = new LinkedHashMap<>();
    public Map<String, String> reasoningEffortMap = new LinkedHashMap<>();
    public String reasoningEffort;
    public List<String> legacyAliases = new ArrayList<>();

    public LLMProviderType providerType() {
        var resolved = providerTypeOrNull();
        if (resolved != null) return resolved;
        throw new IllegalArgumentException("No enum constant " + LLMProviderType.class.getCanonicalName() + "." + type);
    }

    public LLMProviderType providerTypeOrNull() {
        if (type == null || type.isBlank()) return null;
        try {
            return LLMProviderType.fromName(type);
        } catch (IllegalArgumentException ignored) {
            return null;
        }
    }

    public String legacyPropertyPrefix() {
        if (type != null && !type.isBlank()) return type.trim().toLowerCase(Locale.ROOT);
        if (id != null && !id.isBlank()) return id.trim().toLowerCase(Locale.ROOT);
        return null;
    }

    /** Whether the profile can be wired as a connection. The API key may be empty, e.g. for a local server. */
    public boolean hasEndpoint() {
        return id != null && baseUrl != null && !id.isBlank() && !baseUrl.isBlank();
    }

    public boolean usesChatGptPlan() {
        return PROTOCOL_CHATGPT_PLAN.equals(protocol);
    }

    /** Such a connection can only be picked for a chat; nothing else may use its models. */
    public boolean runsOwnAgent() {
        return PROTOCOL_ANTIGRAVITY.equals(protocol);
    }

    public String effectiveDefaultModel() {
        if (defaultModel != null && !defaultModel.isBlank()) return defaultModel.trim();
        if (models != null) {
            for (var model : models) {
                if (model != null && !model.isBlank()) return model.trim();
            }
        }
        var pt = providerTypeOrNull();
        return pt != null ? LLMProviders.getProviderDefaultChatModel(pt) : DEFAULT_CHAT_MODEL;
    }

    public boolean hasModel(String model) {
        return models != null && models.stream().anyMatch(m -> m != null && m.equals(model));
    }

    /** The thinking levels the model takes; empty when the connection does not name any. */
    public List<String> reasoningLevelsFor(String model) {
        var own = model == null || modelReasoningLevels == null ? null : modelReasoningLevels.get(model);
        if (own != null && !own.isEmpty()) return own;
        return reasoningLevels == null ? List.of() : reasoningLevels;
    }

    public boolean hasLegacyAlias(String alias) {
        if (alias == null || alias.isBlank() || legacyAliases == null) return false;
        var target = alias.trim();
        return legacyAliases.stream().anyMatch(a -> a != null && a.equalsIgnoreCase(target));
    }

    public String labelOrType() {
        if (label != null && !label.isBlank()) return label;
        if (id != null && !id.isBlank()) return id;
        return type;
    }

    public String endpointHost() {
        return extractHost(baseUrl);
    }

    public String wireEffort(String level) {
        if (level == null) return null;
        if (reasoningEffortMap == null) return level;
        var mapped = reasoningEffortMap.get(level.toLowerCase(Locale.ROOT));
        return mapped == null || mapped.isBlank() ? level : mapped;
    }

    /**
     * Reverse lookup used when migrating legacy agent.properties; unknown values stay null so the caller
     * can treat them as "off".
     */
    public String internalLevel(String wire) {
        if (wire == null) return null;
        var normalized = wire.trim().toLowerCase(Locale.ROOT);
        if (normalized.isEmpty()) return null;
        if (reasoningEffortMap != null) {
            for (var entry : reasoningEffortMap.entrySet()) {
                if (entry.getValue() != null && entry.getValue().equalsIgnoreCase(normalized)) {
                    return entry.getKey().toLowerCase(Locale.ROOT);
                }
            }
        }
        return normalized;
    }
}
