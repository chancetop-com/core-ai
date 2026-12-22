package ai.core.server.agent;

import ai.core.server.domain.AgentDefinition;
import ai.core.server.domain.AgentPublishedConfig;
import ai.core.server.util.IdLists;
import core.framework.json.JSON;
import core.framework.util.Strings;

public final class AgentExecutableConfigFactory {
    public static AgentPublishedConfig fromEditableDefinition(AgentDefinition definition) {
        var config = new AgentPublishedConfig();
        config.systemPrompt = definition.systemPrompt;
        config.systemPromptId = Strings.isBlank(definition.systemPromptId) ? null : definition.systemPromptId;
        config.model = definition.model;
        config.multiModalModel = definition.multiModalModel;
        config.preferCaptionPath = definition.preferCaptionPath;
        config.temperature = definition.temperature;
        config.thinkingEffort = definition.thinkingEffort;
        config.maxTurns = definition.maxTurns;
        config.timeoutSeconds = definition.timeoutSeconds;
        config.tools = definition.tools;
        config.skillIds = IdLists.cleanOrNull(definition.skillIds);
        config.subAgentIds = IdLists.cleanOrNull(definition.subAgentIds);
        config.subAgentDispatchIds = IdLists.cleanSubsetOrNull(definition.subAgentDispatchIds, config.subAgentIds);
        config.inputTemplate = definition.inputTemplate;
        config.variables = definition.variables;
        config.responseSchema = definition.responseSchema;
        config.responseSchemaStrict = definition.responseSchemaStrict;
        config.outcomeGuard = definition.outcomeGuard;
        config.budgetConfig = definition.budgetConfig;
        config.doomLoopConfig = definition.doomLoopConfig;
        config.decideFailClosed = definition.decideFailClosed;
        config.enableMemory = definition.enableMemory;
        config.sandboxConfig = definition.sandboxConfig;
        config.datasetConfig = definition.datasetConfig;
        config.knowledgeConfig = definition.knowledgeConfig;
        var copy = JSON.fromJSON(AgentPublishedConfig.class, JSON.toJSON(config));
        if (copy.outcomeGuard != null) copy.outcomeGuard.resolvedRubricSnapshot = null;
        return copy;
    }

    public static AgentPublishedConfig fromPublishedConfig(AgentPublishedConfig config) {
        if (config == null) throw new IllegalArgumentException("published agent config is missing");
        var copy = JSON.fromJSON(AgentPublishedConfig.class, JSON.toJSON(config));
        copy.systemPromptId = Strings.isBlank(copy.systemPromptId) ? null : copy.systemPromptId;
        return copy;
    }

    private AgentExecutableConfigFactory() {
    }
}
