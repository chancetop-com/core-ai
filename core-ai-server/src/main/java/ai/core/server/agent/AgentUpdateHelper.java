package ai.core.server.agent;

import ai.core.api.server.agent.CreateAgentRequest;
import ai.core.api.server.agent.UpdateAgentRequest;
import ai.core.server.domain.AgentDefinition;
import ai.core.server.domain.DefinitionType;
import ai.core.server.util.IdLists;
import core.framework.util.Strings;
import core.framework.web.exception.ForbiddenException;

/**
 * Field application for an editable agent update. Extracted from AgentDefinitionService to keep the
 * service focused on authorization, CAS and response assembly.
 *
 * @author core-ai
 */
final class AgentUpdateHelper {
    static void applyCreate(AgentDefinition entity, CreateAgentRequest request) {
        entity.tools = request.tools != null ? AgentViewHelper.toToolRefs(request.tools) : null;
        entity.subAgentIds = IdLists.cleanOrNull(request.subAgentIds);
        entity.subAgentDispatchIds = IdLists.cleanSubsetOrNull(request.subAgentDispatchIds, entity.subAgentIds);
        entity.skillIds = IdLists.cleanOrNull(request.skillIds);
        entity.inputTemplate = request.inputTemplate;
        entity.variables = request.variables;
        entity.type = request.type != null ? DefinitionType.valueOf(request.type) : DefinitionType.AGENT;
        entity.responseSchema = request.responseSchema;
        AgentHarnessConfigValidator.validate(request.responseSchema, request.outcomeGuard, request.budgetConfig, request.doomLoopConfig);
        AgentHarnessConfigMapper.apply(entity, request.responseSchemaStrict, request.outcomeGuard, request.budgetConfig, request.doomLoopConfig, request.decideFailClosed);
        entity.sandboxConfig = request.sandboxConfig != null ? AgentViewHelper.fromSandboxConfigView(request.sandboxConfig) : null;
        entity.datasetConfig = AgentViewHelper.toDatasetConfigs(request.datasetConfig);
        entity.knowledgeConfig = AgentViewHelper.toKnowledgeConfigs(request.knowledgeConfig);
        entity.enableMemory = Boolean.TRUE.equals(request.enableMemory);
    }

    static void apply(AgentDefinition entity, UpdateAgentRequest request, boolean admin) {
        if (request.displayName != null) {
            entity.displayName = AgentDisplayName.normalizeAndValidate(request.displayName);
        }
        if (request.name != null) {
            entity.name = request.name;
            entity.nameKey = AgentNameKey.normalize(entity.name);
        }
        if (request.description != null) entity.description = request.description;
        if (request.systemPrompt != null) entity.systemPrompt = request.systemPrompt;
        if (request.systemPromptId != null) entity.systemPromptId = Strings.isBlank(request.systemPromptId) ? null : request.systemPromptId;
        if (request.model != null) entity.model = request.model;
        if (request.multiModalModel != null) entity.multiModalModel = Strings.isBlank(request.multiModalModel) ? null : request.multiModalModel;
        if (request.preferCaptionPath != null) entity.preferCaptionPath = request.preferCaptionPath;
        if (request.temperature != null) entity.temperature = request.temperature;
        if (request.thinkingEffort != null) entity.thinkingEffort = AgentViewHelper.normalizeThinkingEffort(request.thinkingEffort);
        if (request.maxTurns != null) entity.maxTurns = request.maxTurns;
        if (request.timeoutSeconds != null) entity.timeoutSeconds = request.timeoutSeconds;
        if (request.tools != null) entity.tools = AgentViewHelper.toToolRefs(request.tools);
        if (request.inputTemplate != null) entity.inputTemplate = request.inputTemplate;
        if (request.variables != null) entity.variables = request.variables;
        if (request.responseSchema != null) entity.responseSchema = request.responseSchema;
        AgentHarnessConfigValidator.validate(request.responseSchema, request.outcomeGuard, request.budgetConfig, request.doomLoopConfig);
        AgentHarnessConfigMapper.apply(entity, request.responseSchemaStrict, request.outcomeGuard, request.budgetConfig, request.doomLoopConfig, request.decideFailClosed);
        if (request.type != null) entity.type = DefinitionType.valueOf(request.type);
        if (request.subAgentIds != null) entity.subAgentIds = IdLists.cleanOrNull(request.subAgentIds);
        if (request.subAgentDispatchIds != null) {
            entity.subAgentDispatchIds = IdLists.cleanSubsetOrNull(request.subAgentDispatchIds, entity.subAgentIds);
        } else if (request.subAgentIds != null && entity.subAgentDispatchIds != null) {
            entity.subAgentDispatchIds = IdLists.cleanSubsetOrNull(entity.subAgentDispatchIds, entity.subAgentIds);
        }
        if (request.skillIds != null) entity.skillIds = IdLists.cleanOrNull(request.skillIds);
        if (request.sandboxConfig != null) entity.sandboxConfig = AgentViewHelper.fromSandboxConfigView(request.sandboxConfig);
        if (request.datasetConfig != null) entity.datasetConfig = AgentViewHelper.toDatasetConfigs(request.datasetConfig);
        if (request.knowledgeConfig != null) entity.knowledgeConfig = AgentViewHelper.toKnowledgeConfigs(request.knowledgeConfig);
        if (request.enableMemory != null) entity.enableMemory = request.enableMemory;
        if (request.systemDefault != null) {
            if (Boolean.TRUE.equals(request.systemDefault) && !admin) {
                throw new ForbiddenException("only admin can set agents as system default");
            }
            entity.systemDefault = request.systemDefault;
        }
    }

    private AgentUpdateHelper() {
    }
}
