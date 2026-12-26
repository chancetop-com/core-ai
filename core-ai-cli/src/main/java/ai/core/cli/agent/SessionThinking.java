package ai.core.cli.agent;

import ai.core.agent.Agent;
import ai.core.cli.config.LlmProviderStore;
import ai.core.cli.config.ModelThinking;
import ai.core.cli.config.ServerModelCatalog;
import ai.core.cli.utils.PathUtils;
import ai.core.llm.LLMProviders;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * The thinking level of the model a session runs on, for the {@code /thinking} command. It is the same
 * setting the desktop app shows below its message box.
 *
 * @author xander
 */
public final class SessionThinking {
    public static String label(String level) {
        return ModelThinking.DEFAULT.equals(level) ? "default (the model decides)" : level;
    }

    private static List<String> serverLevels(String model) {
        var listed = ServerModelCatalog.instance().find(model);
        return listed == null ? null : listed.reasoningEfforts;
    }

    private final Agent agent;
    private final LLMProviders providers;
    private final ModelThinking thinking;

    public SessionThinking(Agent agent, LLMProviders providers) {
        this(agent, providers, new ModelThinking(LlmProviderStore.load(), providers, PathUtils.DEFAULT_CONFIG, SessionThinking::serverLevels));
    }

    SessionThinking(Agent agent, LLMProviders providers, ModelThinking thinking) {
        this.agent = agent;
        this.providers = providers;
        this.thinking = thinking;
    }

    public String model() {
        var model = agent.getModel();
        return model != null ? model : agent.getLLMProvider().config.getModel();
    }

    public String level() {
        return thinking.level(connectionId(), model());
    }

    public List<String> choices() {
        var levels = new ArrayList<>(thinking.levels(connectionId(), model()));
        levels.add(ModelThinking.DEFAULT);
        return levels;
    }

    /** Applies from the next request on; returns what to tell the user. */
    public String set(String wanted) {
        var level = wanted.trim().toLowerCase(Locale.ROOT);
        var applied = thinking.pick(connectionId(), model(), "default".equals(level) ? ModelThinking.DEFAULT : level);
        return "Thinking of " + model() + " set to " + label(applied);
    }

    private String connectionId() {
        return providers.getProviderId(agent.getLLMProvider());
    }
}
