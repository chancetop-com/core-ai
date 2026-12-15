package ai.core.server.evaluation.service;

import ai.core.server.agent.AgentDefinitionStore;
import ai.core.server.agent.AgentDependencyAccessPolicy;
import ai.core.server.agent.AgentExecutableConfigFactory;
import ai.core.server.agent.SubAgentAssembler;
import ai.core.server.apiuser.PermissionService;
import ai.core.server.domain.AgentDefinition;
import ai.core.server.domain.AgentPublishedConfig;
import ai.core.server.domain.AgentSandboxConfig;
import ai.core.server.domain.AgentStatus;
import ai.core.server.domain.DefinitionType;
import ai.core.server.domain.ToolRef;
import ai.core.server.evaluation.EvalHashing;
import ai.core.server.evaluation.domain.CandidateSnapshotEntity;
import ai.core.server.evaluation.domain.EvalBodies;
import ai.core.server.evaluation.domain.EvalEnums;
import ai.core.server.evaluation.domain.EvaluationEntity;
import ai.core.server.evaluation.store.EvaluationStore;
import ai.core.server.skill.SkillToolAssembler;
import ai.core.server.systemprompt.SystemPromptService;
import ai.core.server.tool.ToolRegistryService;
import ai.core.server.util.IdLists;
import ai.core.tool.ToolCall;
import ai.core.tool.registry.ListToolProvider;
import ai.core.tool.registry.ToolRegistry;
import ai.core.tool.registry.ToolRegistryFactory;
import ai.core.utils.JsonUtil;
import core.framework.inject.Inject;

import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

/**
 * Freezes the exact agent configuration an evaluation run executes, including declared tool
 * schemas when running under the {@code MOCK_TOOLS} profile.
 *
 * @author stephen
 */
public class EvalSnapshotBuilder {
    @Inject
    AgentDefinitionStore agentDefinitionStore;
    @Inject
    SystemPromptService systemPromptService;
    @Inject
    PermissionService permissionService;
    @Inject
    EvaluationStore evaluationStore;
    @Inject
    ToolRegistryService toolRegistryService;
    @Inject
    SkillToolAssembler skillToolAssembler;
    @Inject
    SubAgentAssembler subAgentAssembler;

    public CandidateSnapshotEntity build(EvaluationEntity evaluation, EvalEnums.Source source, String actorId) {
        return build(evaluation, source, EvalEnums.Profile.OFFLINE_TEXT, actorId);
    }

    public CandidateSnapshotEntity build(EvaluationEntity evaluation, EvalEnums.Source source,
                                         EvalEnums.Profile profile, String actorId) {
        var resolvedProfile = profile == null ? EvalEnums.Profile.OFFLINE_TEXT : profile;
        var definition = agentDefinitionStore.get(evaluation.agentId)
            .orElseThrow(() -> new EvalValidationException("agentId", "agent not found: " + evaluation.agentId));
        permissionService.check(actorId, PermissionService.RESOURCE_TYPE_AGENT, definition.id);
        var config = configFor(definition, source, actorId);
        if (resolvedProfile == EvalEnums.Profile.MOCK_TOOLS) {
            requireMockToolsCapable(config);
        } else {
            requireOfflineCapable(config);
        }
        var body = buildBody(evaluation.id, definition, config, source, resolvedProfile, actorId);
        var fingerprint = EvalHashing.hashObject(body);
        for (var existing : evaluationStore.listSnapshots(evaluation.id)) {
            if (fingerprint.equals(existing.fingerprint)) return existing;
        }
        var entity = new CandidateSnapshotEntity();
        entity.id = UUID.randomUUID().toString();
        entity.evaluationId = evaluation.id;
        entity.agentId = definition.id;
        entity.source = source.name();
        entity.sourceRevision = body.sourceRevision;
        entity.fingerprint = fingerprint;
        entity.snapshotJson = JsonUtil.toJson(body);
        entity.createdBy = actorId;
        entity.createdAt = ZonedDateTime.now();
        evaluationStore.insertSnapshot(entity);
        return entity;
    }

    private EvalBodies.CandidateSnapshotBody buildBody(String evaluationId, AgentDefinition definition,
                                                       AgentPublishedConfig config, EvalEnums.Source source,
                                                       EvalEnums.Profile profile, String actorId) {
        var body = new EvalBodies.CandidateSnapshotBody();
        body.agentId = definition.id;
        body.source = source.name();
        body.sourceRevision = definition.definitionRevision != null
            ? "revision:" + definition.definitionRevision
            : "updated:" + (definition.updatedAt == null ? "unknown" : definition.updatedAt);
        body.name = definition.name;
        body.description = definition.description;
        body.definitionType = definition.type.name();
        body.systemPrompt = resolveSystemPrompt(config);
        body.model = config.model;
        body.multiModalModel = config.multiModalModel;
        body.temperature = config.temperature;
        body.thinkingEffort = config.thinkingEffort;
        body.maxTurns = config.maxTurns;
        body.timeoutSeconds = config.timeoutSeconds;
        body.inputTemplate = config.inputTemplate;
        body.variables = config.variables;
        body.responseSchema = config.responseSchema;
        body.memoryEnabled = Boolean.FALSE;
        body.modelVersionPinned = Boolean.FALSE;
        body.capabilityNotes = new ArrayList<>();
        body.capabilityNotes.add("memory is disabled for isolated evaluation trials");
        body.capabilityNotes.add("the upstream model version may roll; strict reproducibility is not guaranteed");
        if (profile == EvalEnums.Profile.MOCK_TOOLS) {
            body.declaredTools = freezeDeclaredTools(evaluationId, config, actorId);
            body.capabilityNotes.add("tools are frozen and executed through MOCK_TOOLS interception; real external tools are disabled");
        }
        return body;
    }

    public AgentDefinition detachedDefinition(EvalBodies.CandidateSnapshotBody snapshot, String actorId,
                                              int maxTurns, int timeoutSeconds) {
        var definition = new AgentDefinition();
        definition.id = snapshot.agentId;
        definition.userId = actorId;
        definition.name = snapshot.name;
        definition.description = snapshot.description;
        definition.type = DefinitionType.valueOf(snapshot.definitionType == null ? "AGENT" : snapshot.definitionType);
        definition.status = AgentStatus.PUBLISHED;
        var config = new AgentPublishedConfig();
        config.systemPrompt = snapshot.systemPrompt;
        config.systemPromptId = null;
        config.model = snapshot.model;
        config.multiModalModel = snapshot.multiModalModel;
        config.temperature = snapshot.temperature;
        config.thinkingEffort = snapshot.thinkingEffort;
        config.maxTurns = maxTurns;
        config.timeoutSeconds = timeoutSeconds;
        config.inputTemplate = snapshot.inputTemplate;
        config.variables = snapshot.variables;
        config.responseSchema = snapshot.responseSchema;
        config.enableMemory = Boolean.FALSE;
        definition.publishedConfig = config;
        var sandbox = new AgentSandboxConfig();
        sandbox.enabled = Boolean.FALSE;
        definition.sandboxConfig = sandbox;
        return definition;
    }

    private AgentPublishedConfig configFor(AgentDefinition definition, EvalEnums.Source source, String actorId) {
        if (source == EvalEnums.Source.DRAFT) {
            if (!AgentDependencyAccessPolicy.isOwnedEditable(definition, actorId)) {
                throw new EvalValidationException("source", "draft source requires the agent owner");
            }
            if (definition.type != DefinitionType.AGENT) {
                throw new EvalValidationException("source", "only AGENT definitions are supported in this phase");
            }
            return AgentExecutableConfigFactory.fromEditableDefinition(definition);
        }
        if (definition.status != AgentStatus.PUBLISHED || definition.publishedConfig == null
            || !AgentDependencyAccessPolicy.hasValidatedPublishedSkills(definition.publishedConfig)) {
            throw new EvalValidationException("source", "agent has no usable published configuration");
        }
        if (definition.type != DefinitionType.AGENT) {
            throw new EvalValidationException("source", "only AGENT definitions are supported in this phase");
        }
        return AgentExecutableConfigFactory.fromPublishedConfig(definition.publishedConfig);
    }

    private void requireOfflineCapable(AgentPublishedConfig config) {
        var gaps = new ArrayList<String>();
        if (config.tools != null && !config.tools.isEmpty()) gaps.add("tools");
        if (!IdLists.clean(config.skillIds).isEmpty()) gaps.add("skills");
        if (!IdLists.clean(config.subAgentIds).isEmpty()) gaps.add("subagents");
        if (config.datasetConfig != null && !config.datasetConfig.isEmpty()) gaps.add("datasets");
        if (config.sandboxConfig != null) gaps.add("sandbox");
        if (!gaps.isEmpty()) {
            throw new EvalValidationException("source",
                "OFFLINE_TEXT cannot execute agent capabilities: " + String.join(", ", gaps)
                    + "; remove them or wait for the isolated sandbox profile");
        }
    }

    private void requireMockToolsCapable(AgentPublishedConfig config) {
        var gaps = new ArrayList<String>();
        if (config.datasetConfig != null && !config.datasetConfig.isEmpty()) gaps.add("datasets");
        if (config.sandboxConfig != null) gaps.add("sandbox");
        if (!gaps.isEmpty()) {
            throw new EvalValidationException("source",
                "MOCK_TOOLS cannot execute agent capabilities: " + String.join(", ", gaps)
                    + "; remove them or wait for the isolated sandbox profile");
        }
    }

    private List<EvalBodies.DeclaredTool> freezeDeclaredTools(String evaluationId, AgentPublishedConfig config, String actorId) {
        ToolRegistry registry = resolveToolRegistry(evaluationId, config, actorId);
        var declared = new ArrayList<EvalBodies.DeclaredTool>();
        var calls = new ArrayList<ToolCall>(registry.getToolCalls());
        calls.sort(Comparator.comparing(ToolCall::getName, Comparator.nullsLast(String::compareTo)));
        for (var call : calls) {
            if (call.getName() == null || call.getName().isBlank()) continue;
            var item = new EvalBodies.DeclaredTool();
            item.name = call.getName();
            item.description = call.getDescription();
            item.source = call.getSourceType();
            item.parametersSchemaJson = JsonUtil.toJson(call.toJsonSchema());
            item.schemaHash = EvalHashing.sha256Hex(item.parametersSchemaJson);
            declared.add(item);
        }
        return declared;
    }

    private ToolRegistry resolveToolRegistry(String evaluationId, AgentPublishedConfig config, String actorId) {
        var scopeId = "eval-snapshot:" + evaluationId;
        var toolRefs = config.tools == null ? List.<ToolRef>of() : config.tools;
        ToolRegistry registry = toolRegistryService != null
            ? toolRegistryService.resolveToToolRegistry(toolRefs, scopeId, actorId)
            : ToolRegistryFactory.createEmpty();
        if (skillToolAssembler != null && !IdLists.clean(config.skillIds).isEmpty()) {
            skillToolAssembler.attach(config.skillIds, registry);
        }
        if (subAgentAssembler != null && !IdLists.clean(config.subAgentIds).isEmpty()) {
            var subAgents = subAgentAssembler.assemble(config.subAgentIds, scopeId, actorId);
            if (!subAgents.isEmpty()) {
                registry.registerProvider(ListToolProvider.of("sub-agents", new ArrayList<>(subAgents)));
            }
        }
        return registry;
    }

    private String resolveSystemPrompt(AgentPublishedConfig config) {
        if (config.systemPromptId != null && !config.systemPromptId.isBlank()) {
            try {
                return systemPromptService.resolveContent(config.systemPromptId);
            } catch (RuntimeException e) {
                throw new EvalValidationException("source", "managed prompt is unavailable: " + config.systemPromptId, e);
            }
        }
        return config.systemPrompt;
    }
}
