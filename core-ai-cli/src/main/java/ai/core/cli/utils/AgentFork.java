package ai.core.cli.utils;

import ai.core.agent.Agent;
import ai.core.cli.log.SubAgentLogLifecycle;
import ai.core.cli.plugin.PluginGuards;
import ai.core.persistence.PersistenceProvider;
import ai.core.tool.ToolCall;

import java.util.List;
import java.util.Objects;

/**
* author cyril
* description Forks a background agent from a running one. A fork has no approval step, so it never inherits the
* tools of its source: every caller lists the tools the fork may use.
* createTime  2026/5/11
**/
public final class AgentFork {

    public static Agent fork(Agent source, ForkConfig config) {
        var forked = forkConfigOnly(source, config);
        // extraction agents consume the full display history, not the compressed context
        forked.restoreHistory(source.getHistory());
        return forked;
    }

    public static Agent forkConfigOnly(Agent source, ForkConfig config) {
        var builder = Agent.builder()
                .llmProvider(source.getLLMProvider())
                .model(source.getModel())
                .systemPrompt(source.getSystemPrompt())
                .systemPromptSection(source::getSystemPromptAppendix)
                .toolCalls(config.toolCalls)
                .maxTurn(config.maxTurns)
                .temperature(config.temperature)
                .compression(config.compression)
                .persistenceProvider(config.persistenceProvider)
                .addAgentLifecycle(new SubAgentLogLifecycle(config.name));
        var guards = PluginGuards.fromEnvironment();
        if (guards != null) builder.addAgentLifecycle(guards);
        return builder.build();
    }

    private AgentFork() {
    }


    public record ForkConfig(String name, int maxTurns, double temperature,
                              boolean compression, PersistenceProvider persistenceProvider,
                              List<ToolCall> toolCalls) {
        public ForkConfig {
            Objects.requireNonNull(toolCalls, "a fork must list its tools");
        }
    }
}
