package ai.core.cli.config;

import ai.core.cli.agent.AgentSessionRunnerHelper;
import ai.core.llm.LLMProviderType;
import ai.core.llm.LLMProviders;
import ai.core.llm.domain.ReasoningEffort;

import java.nio.file.Path;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;

/**
 * How much each model thinks. The user picks a level per model of a connection. A model without a pick
 * follows the level of its connection, as long as it takes that one. Levels apply from the next request
 * on, so nothing has to restart and no running turn is cut off.
 *
 * @author xander
 */
public final class ModelThinking {
    /** No level is sent, so the model decides. */
    public static final String DEFAULT = "off";

    /** Puts everything that is saved into effect. */
    public static void apply(LlmProviderStore store, LLMProviders providers) {
        for (var id : providers.getProviderIds()) {
            var connectionId = connectionId(id);
            var sent = new HashMap<String, String>();
            var profile = store.profile(connectionId).orElse(null);
            if (profile != null) sent.putAll(unsupportedLevels(profile));
            store.thinkingLevels(connectionId).forEach((model, level) -> sent.put(model, sent(profile, model, level)));
            providers.getProviderById(id).config.setModelReasoningEfforts(sent);
        }
    }

    /** The levels to offer for a server model; null when nothing is known, empty when it leaves no choice. */
    public static List<String> serverLevels(List<String> declared) {
        return declared == null || declared.isEmpty() ? null : List.copyOf(ServerThinkingLevels.offered(declared).keySet());
    }

    /** The level of the connection must not reach a model that does not take it. */
    private static Map<String, String> unsupportedLevels(LlmProviderProfile profile) {
        var sent = new HashMap<String, String>();
        if (profile.reasoningEffort == null) return sent;
        for (var model : profile.models) {
            if (model != null && !takes(profile, model, profile.reasoningEffort)) sent.put(model, "");
        }
        return sent;
    }

    private static String sent(LlmProviderProfile profile, String model, String level) {
        if (DEFAULT.equals(level)) return "";
        if (profile == null) return level;
        return takes(profile, model, level) ? profile.wireEffort(level) : "";
    }

    private static boolean takes(LlmProviderProfile profile, String model, String level) {
        var levels = profile.reasoningLevelsFor(model);
        return levels.isEmpty() || LlmProviderValidator.findMatchingLevel(levels, level) != null;
    }

    private static String connectionId(String id) {
        return LLMProviderType.LITELLM.getName().equalsIgnoreCase(id) ? LLMProviders.SERVER_CONNECTION_ID : id;
    }

    private static boolean isServer(String connectionId) {
        return LLMProviders.SERVER_CONNECTION_ID.equalsIgnoreCase(connectionId);
    }

    private final LlmProviderStore store;
    private final LLMProviders providers;
    private final Path agentPropertiesFile;
    private final Function<String, List<String>> serverLevels;

    /** @param serverLevels the levels a server model declares, or null when they are not known */
    public ModelThinking(LlmProviderStore store, LLMProviders providers, Path agentPropertiesFile,
                         Function<String, List<String>> serverLevels) {
        this.store = store;
        this.providers = providers;
        this.agentPropertiesFile = agentPropertiesFile;
        this.serverLevels = serverLevels;
    }

    /** The levels the model can be set to, besides {@link #DEFAULT}. */
    public List<String> levels(String connection, String model) {
        return List.copyOf(offered(connectionId(connection), model).keySet());
    }

    /** The level in effect. Another process may have changed it, so what is saved is read and applied first. */
    public String level(String connection, String model) {
        store.reload();
        apply(store, providers);
        var connectionId = connectionId(connection);
        var profile = store.profile(connectionId).orElse(null);
        var picked = store.thinkingLevels(connectionId).get(model);
        if (profile != null) {
            var level = picked == null ? profile.reasoningEffort : picked;
            return level != null && (DEFAULT.equals(level) || takes(profile, model, level)) ? level : DEFAULT;
        }
        var level = picked == null ? legacyLevel(connectionId) : picked;
        if (level == null || DEFAULT.equals(level)) return DEFAULT;
        return isServer(connectionId) ? ServerThinkingLevels.shown(level, serverLevels.apply(model)) : level;
    }

    /** Saves a level for the model and puts it into effect; returns it the way it is shown. */
    public String pick(String connection, String model, String level) {
        var connectionId = connectionId(connection);
        var wanted = level.trim().toLowerCase(Locale.ROOT);
        store.setThinkingLevel(connectionId, model, DEFAULT.equals(wanted) ? DEFAULT : savedValue(connectionId, model, wanted));
        return level(connectionId, model);
    }

    private String savedValue(String connectionId, String model, String wanted) {
        var offered = offered(connectionId, model);
        var exact = offered.get(wanted);
        if (exact != null) return exact;
        // "medium" and other names for a standard level
        var standard = ReasoningEffort.fromString(wanted);
        var name = standard == null ? null : standard.name().toLowerCase(Locale.ROOT);
        if (name != null && offered.containsValue(name)) return name;
        throw new IllegalArgumentException("level " + wanted + " is not supported by " + model
                + " (use " + String.join(", ", offered.keySet()) + " or off)");
    }

    /** What the user sees to what is saved. */
    private Map<String, String> offered(String connectionId, String model) {
        if (isServer(connectionId)) return ServerThinkingLevels.offered(serverLevels.apply(model));
        var levels = store.profile(connectionId).map(profile -> profile.reasoningLevelsFor(model)).orElse(List.of());
        var offered = new LinkedHashMap<String, String>();
        (levels.isEmpty() ? ServerThinkingLevels.STANDARD : levels)
                .forEach(name -> offered.put(name.toLowerCase(Locale.ROOT), name.toLowerCase(Locale.ROOT)));
        return offered;
    }

    private String legacyLevel(String connectionId) {
        var prefix = isServer(connectionId) ? LLMProviderType.LITELLM.getName() : connectionId;
        var effort = AgentSessionRunnerHelper.loadReasoningEffortFromExtraBody(agentPropertiesFile, prefix, true);
        return effort == null ? null : effort.name().toLowerCase(Locale.ROOT);
    }
}
