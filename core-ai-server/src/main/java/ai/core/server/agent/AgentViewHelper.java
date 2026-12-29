package ai.core.server.agent;

import ai.core.api.server.agent.AgentDatasetConfigView;
import ai.core.api.server.agent.AgentDefinitionView;
import ai.core.api.server.agent.AgentKnowledgeConfigView;
import ai.core.api.server.agent.AgentQualityReceiptView;
import ai.core.api.server.agent.SandboxConfigView;
import ai.core.api.server.session.IdName;
import ai.core.api.server.tool.ToolRefView;
import ai.core.llm.domain.ReasoningEffort;
import ai.core.server.domain.AgentDatasetConfig;
import ai.core.server.domain.AgentDefinition;
import ai.core.server.domain.AgentKnowledgeConfig;
import ai.core.server.domain.AgentPublishedConfig;
import ai.core.server.domain.AgentSandboxConfig;
import ai.core.server.domain.AgentStatus;
import ai.core.server.domain.DatasetPermission;
import ai.core.server.domain.DefinitionType;
import ai.core.server.domain.ToolRef;
import ai.core.server.skill.SkillService;
import ai.core.server.tool.ToolRefMapper;
import ai.core.server.user.UserStore;
import ai.core.server.util.IdLists;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Static view conversion helpers extracted from {@link AgentDefinitionService}
 * to keep file length under the checkstyle limit.
 *
 * @author stephen
 */
final class AgentViewHelper {

    @SuppressFBWarnings("CFS_CONFUSING_FUNCTION_SEMANTICS")
    static AgentDefinitionView buildDetailedView(AgentDefinition entity, AgentDefinitionStore store, UserStore userStore, SkillService skillService) {
        var view = buildView(entity, Map.of(), skillNames(entity.skillIds, skillService));
        view.name = entity.name;
        view.description = entity.description;
        view.displayName = entity.displayName;
        view.createdBy = userName(userStore, entity.userId);
        view.updatedBy = userName(userStore, lastModifiedBy(entity));
        if (view.subAgents != null) {
            view.subAgents.forEach(sa -> sa.name = agentName(store, sa.id));
        }
        return view;
    }

    @SuppressFBWarnings("CFS_CONFUSING_FUNCTION_SEMANTICS")
    static AgentDefinitionView buildPublishedView(AgentDefinition entity, AgentDefinitionStore store, UserStore userStore, SkillService skillService) {
        var view = new AgentDefinitionView();
        view.id = entity.id;
        view.name = catalogName(entity);
        view.description = entity.publishedName != null ? entity.publishedDescription : entity.description;
        view.displayName = catalogDisplayName(entity);
        view.publishedName = entity.publishedName;
        view.publishedDescription = entity.publishedDescription;
        view.publishedDisplayName = entity.publishedDisplayName;
        view.status = entity.status != null ? entity.status.name() : null;
        view.type = entity.type != null ? entity.type.name() : DefinitionType.AGENT.name();
        view.systemDefault = entity.systemDefault;
        view.definitionRevision = entity.definitionRevision == null ? 0 : entity.definitionRevision;
        view.publishedDefinitionRevision = entity.qualityReceipt != null ? entity.qualityReceipt.definitionRevision : null;
        view.createdBy = userName(userStore, entity.userId);
        view.updatedBy = userName(userStore, lastModifiedBy(entity));
        view.publishedAt = entity.publishedAt;
        view.createdAt = entity.createdAt;
        view.updatedAt = entity.updatedAt;
        if (entity.publishedConfig != null) {
            applyPublishedConfiguration(view, entity.publishedConfig);
            applyPublishedReferences(view, entity.publishedConfig, store, skillService);
        }
        return view;
    }

    private static void applyPublishedConfiguration(AgentDefinitionView view, AgentPublishedConfig published) {
        view.model = published.model;
        view.multiModalModel = published.multiModalModel;
        view.preferCaptionPath = published.preferCaptionPath;
        view.temperature = published.temperature;
        view.thinkingEffort = normalizeThinkingEffort(published.thinkingEffort);
        view.maxTurns = published.maxTurns;
        view.timeoutSeconds = published.timeoutSeconds;
        view.inputTemplate = published.inputTemplate;
        view.variables = published.variables;
        view.enableMemory = published.enableMemory;
        view.responseSchema = published.responseSchema;
        view.responseSchemaStrict = published.responseSchemaStrict;
    }

    private static void applyPublishedReferences(AgentDefinitionView view, AgentPublishedConfig published,
                                                 AgentDefinitionStore store, SkillService skillService) {
        view.subAgentIds = IdLists.cleanOrNull(published.subAgentIds);
        view.subAgentDispatchIds = IdLists.cleanSubsetOrNull(published.subAgentDispatchIds, view.subAgentIds);
        view.skillIds = IdLists.cleanOrNull(published.skillIds);
        var skillNameMap = skillNames(view.skillIds, skillService);
        view.subAgents = view.subAgentIds != null ? view.subAgentIds.stream()
                .map(id -> {
                    var v = new IdName();
                    v.id = id;
                    v.name = publishedAgentName(store, id);
                    return v;
                })
                .toList() : null;
        view.skills = view.skillIds != null ? view.skillIds.stream()
                .map(id -> {
                    var v = new IdName();
                    v.id = id;
                    v.name = skillNameMap.getOrDefault(id, id);
                    return v;
                })
                .toList() : null;
    }

    // one lookup for the whole reference set: reading each skill separately loads its content/resources payload
    private static Map<String, String> skillNames(List<String> skillIds, SkillService skillService) {
        var ids = IdLists.clean(skillIds);
        if (ids.isEmpty()) return Map.of();
        try {
            return skillService.batchResolve(new HashSet<>(ids));
        } catch (Exception e) {
            return Map.of();
        }
    }

    static String lastModifiedBy(AgentDefinition entity) {
        return entity.updatedBy != null ? entity.updatedBy : entity.userId;
    }

    private static String userName(UserStore userStore, String userId) {
        if (userId == null) return null;
        return userStore.get(userId).map(u -> u.name).orElse(userId);
    }

    private static String agentName(AgentDefinitionStore store, String agentId) {
        try {
            return store.get(agentId).map(a -> a.name).orElse(agentId);
        } catch (Exception e) {
            return agentId;
        }
    }

    private static String publishedAgentName(AgentDefinitionStore store, String agentId) {
        try {
            return store.get(agentId).map(AgentViewHelper::catalogName).orElse(agentId);
        } catch (Exception e) {
            return agentId;
        }
    }

    static AgentDefinitionView buildView(AgentDefinition entity, Map<String, String> subAgentNameMap, Map<String, String> skillNameMap) {
        var view = new AgentDefinitionView();
        applyIdentity(view, entity);
        applyConfiguration(view, entity);
        applyReferences(view, entity, subAgentNameMap, skillNameMap);
        view.status = entity.status != null ? entity.status.name() : null;
        view.definitionRevision = entity.definitionRevision == null ? 0 : entity.definitionRevision;
        view.hasUnpublishedChanges = AgentPublishDrift.hasUnpublishedChanges(entity);
        view.publishedDefinitionRevision = entity.qualityReceipt != null ? entity.qualityReceipt.definitionRevision : null;
        view.publishedName = entity.publishedName;
        view.publishedDescription = entity.publishedDescription;
        view.publishedDisplayName = entity.publishedDisplayName;
        view.quality = toReceiptView(entity.qualityReceipt);
        view.forkedFrom = entity.forkedFrom;
        view.forkedAt = entity.forkedAt;
        view.publishedAt = entity.publishedAt;
        view.createdAt = entity.createdAt;
        view.updatedAt = entity.updatedAt;
        view.sandboxConfig = toSandboxConfigView(entity.sandboxConfig);
        view.datasetConfig = toDatasetConfigViews(entity.datasetConfig);
        view.knowledgeConfig = toKnowledgeConfigViews(entity.knowledgeConfig);
        return view;
    }

    // List rows are catalog cards: prompts and schemas are editor detail payloads. systemPrompt
    // alone was ~1.1 MB of a 1.7 MB /api/agents response in UAT, and no list screen renders it.
    static AgentDefinitionView buildListView(AgentDefinition entity, Map<String, String> subAgentNameMap, Map<String, String> skillNameMap) {
        var view = buildView(entity, subAgentNameMap, skillNameMap);
        view.systemPrompt = null;
        view.inputTemplate = null;
        view.responseSchema = null;
        view.outcomeGuard = null;
        return view;
    }

    private static void applyIdentity(AgentDefinitionView view, AgentDefinition entity) {
        view.id = entity.id;
        view.name = catalogName(entity);
        view.description = catalogDescription(entity);
        view.displayName = catalogDisplayName(entity);
    }

    private static void applyConfiguration(AgentDefinitionView view, AgentDefinition entity) {
        view.systemPrompt = entity.systemPrompt;
        view.systemPromptId = entity.systemPromptId;
        view.model = entity.model;
        view.multiModalModel = entity.multiModalModel;
        view.preferCaptionPath = entity.preferCaptionPath;
        view.temperature = entity.temperature;
        view.thinkingEffort = normalizeThinkingEffort(entity.thinkingEffort);
        view.maxTurns = entity.maxTurns;
        view.timeoutSeconds = entity.timeoutSeconds;
        view.tools = toToolRefViews(entity.tools);
        view.inputTemplate = entity.inputTemplate;
        view.variables = entity.variables;
        view.systemDefault = entity.systemDefault;
        view.enableMemory = entity.enableMemory;
        view.type = entity.type != null ? entity.type.name() : DefinitionType.AGENT.name();
        view.responseSchema = entity.responseSchema;
        view.responseSchemaStrict = entity.responseSchemaStrict;
        view.outcomeGuard = AgentHarnessConfigMapper.toView(entity.outcomeGuard);
        view.budgetConfig = AgentHarnessConfigMapper.toView(entity.budgetConfig);
        view.doomLoopConfig = AgentHarnessConfigMapper.toView(entity.doomLoopConfig);
        view.decideFailClosed = entity.decideFailClosed;
    }

    private static void applyReferences(AgentDefinitionView view, AgentDefinition entity,
                                        Map<String, String> subAgentNameMap, Map<String, String> skillNameMap) {
        view.subAgentIds = IdLists.cleanOrNull(entity.subAgentIds);
        view.subAgentDispatchIds = IdLists.cleanSubsetOrNull(entity.subAgentDispatchIds, view.subAgentIds);
        view.skillIds = IdLists.cleanOrNull(entity.skillIds);
        view.subAgents = view.subAgentIds != null ? view.subAgentIds.stream()
                .map(id -> {
                    var v = new IdName();
                    v.id = id;
                    v.name = subAgentNameMap.getOrDefault(id, id);
                    return v;
                })
                .toList() : null;
        view.skills = view.skillIds != null ? view.skillIds.stream()
                .map(id -> {
                    var v = new IdName();
                    v.id = id;
                    v.name = skillNameMap.getOrDefault(id, id);
                    return v;
                })
                .toList() : null;
    }

    static String catalogName(AgentDefinition entity) {
        return entity.status == AgentStatus.PUBLISHED && entity.publishedName != null
            ? entity.publishedName : entity.name;
    }

    static String catalogDescription(AgentDefinition entity) {
        return entity.status == AgentStatus.PUBLISHED && entity.publishedDescription != null
            ? entity.publishedDescription : entity.description;
    }

    static String catalogDisplayName(AgentDefinition entity) {
        return entity.status == AgentStatus.PUBLISHED && entity.publishedName != null
            ? entity.publishedDisplayName : entity.displayName;
    }

    static AgentQualityReceiptView toReceiptView(ai.core.server.domain.AgentQualityReceipt receipt) {
        if (receipt == null) return null;
        var view = new AgentQualityReceiptView();
        view.runId = receipt.runId;
        view.policyRevision = receipt.policyRevision;
        view.definitionRevision = receipt.definitionRevision;
        view.executionCandidateHash = receipt.executionCandidateHash;
        view.metadataHash = receipt.metadataHash;
        view.gateResult = receipt.gateResult;
        view.exempted = receipt.exempted;
        view.exemptionReason = receipt.exemptionReason;
        view.ruleResultDigest = receipt.ruleResultDigest;
        view.routeFingerprint = receipt.routeFingerprint;
        view.warnCount = receipt.warnCount;
        view.publishedAt = receipt.publishedAt;
        return view;
    }

    static String normalizeThinkingEffort(String value) {
        var effort = ReasoningEffort.fromString(value);
        return effort != null ? effort.name().toLowerCase(Locale.ROOT) : null;
    }

    static List<ToolRef> toToolRefs(List<ToolRefView> views) {
        if (views == null || views.isEmpty()) {
            return null;
        }
        return views.stream().map(ToolRefMapper::toDomain).toList();
    }

    static List<ToolRefView> toToolRefViews(List<ToolRef> refs) {
        if (refs == null) return null;
        return refs.stream().map(ToolRefMapper::toView).toList();
    }

    static SandboxConfigView toSandboxConfigView(AgentSandboxConfig config) {
        if (config == null) return null;
        var view = new SandboxConfigView();
        view.enabled = config.enabled;
        view.image = config.image;
        view.memoryLimitMb = config.memoryLimitMb;
        view.cpuLimitMillicores = config.cpuLimitMillicores;
        view.timeoutSeconds = config.timeoutSeconds;
        view.networkEnabled = config.networkEnabled;
        view.gitRepoUrl = config.gitRepoUrl;
        view.gitBranch = config.gitBranch;
        view.tmpSizeLimit = config.tmpSizeLimit;
        view.maxAsyncTasks = config.maxAsyncTasks;
        view.envVars = config.environmentVariables;
        view.workspaceEnabled = config.workspaceEnabled;
        view.workspaceSizeGb = config.workspaceSizeGb;
        view.workspaceProfile = config.workspaceProfile;
        view.workspaceBootstrapScript = config.workspaceBootstrapScript;
        view.workspaceStartScript = config.workspaceStartScript;
        view.workspaceIdleSleepMinutes = config.workspaceIdleSleepMinutes;
        return view;
    }

    static AgentSandboxConfig fromSandboxConfigView(SandboxConfigView view) {
        if (view == null) return null;
        var config = new AgentSandboxConfig();
        config.enabled = view.enabled;
        config.image = view.image;
        config.memoryLimitMb = view.memoryLimitMb;
        config.cpuLimitMillicores = view.cpuLimitMillicores;
        config.timeoutSeconds = view.timeoutSeconds;
        config.networkEnabled = view.networkEnabled;
        config.gitRepoUrl = view.gitRepoUrl;
        config.gitBranch = view.gitBranch;
        config.tmpSizeLimit = view.tmpSizeLimit;
        config.maxAsyncTasks = view.maxAsyncTasks;
        config.environmentVariables = view.envVars;
        config.workspaceEnabled = view.workspaceEnabled;
        config.workspaceSizeGb = view.workspaceSizeGb;
        config.workspaceProfile = view.workspaceProfile;
        config.workspaceBootstrapScript = view.workspaceBootstrapScript;
        config.workspaceStartScript = view.workspaceStartScript;
        config.workspaceIdleSleepMinutes = view.workspaceIdleSleepMinutes;
        return config;
    }

    static List<AgentDatasetConfig> toDatasetConfigs(List<AgentDatasetConfigView> views) {
        if (views == null || views.isEmpty()) return null;
        return views.stream().map(v -> {
            var config = new AgentDatasetConfig();
            config.datasetId = v.datasetId;
            config.permission = v.permission != null ? DatasetPermission.valueOf(v.permission) : DatasetPermission.READ;
            config.isOutput = v.isOutput;
            return config;
        }).toList();
    }

    static List<AgentDatasetConfigView> toDatasetConfigViews(List<AgentDatasetConfig> configs) {
        if (configs == null) return null;
        return configs.stream().map(c -> {
            var view = new AgentDatasetConfigView();
            view.datasetId = c.datasetId;
            view.permission = c.permission.name();
            view.isOutput = c.isOutput;
            return view;
        }).toList();
    }

    static List<AgentKnowledgeConfig> toKnowledgeConfigs(List<AgentKnowledgeConfigView> views) {
        if (views == null || views.isEmpty()) return null;
        var byId = new LinkedHashMap<String, AgentKnowledgeConfig>();
        for (var v : views) {
            if (v == null || v.knowledgeBaseId == null || v.knowledgeBaseId.isBlank()) continue;
            var id = v.knowledgeBaseId.strip();
            var config = new AgentKnowledgeConfig();
            config.knowledgeBaseId = id;
            config.allowPropose = Boolean.TRUE.equals(v.allowPropose);
            byId.put(id, config);
        }
        return byId.isEmpty() ? null : List.copyOf(byId.values());
    }

    static List<AgentKnowledgeConfigView> toKnowledgeConfigViews(List<AgentKnowledgeConfig> configs) {
        if (configs == null || configs.isEmpty()) return null;
        return configs.stream().map(c -> {
            var view = new AgentKnowledgeConfigView();
            view.knowledgeBaseId = c.knowledgeBaseId;
            view.allowPropose = Boolean.TRUE.equals(c.allowPropose);
            return view;
        }).toList();
    }

    static String resolveOutputDatasetId(AgentDefinition definition) {
        var configs = resolveDatasetConfig(definition);
        if (configs == null) return null;
        return configs.stream()
                .filter(c -> c.isOutput != null && c.isOutput)
                .findFirst()
                .map(c -> c.datasetId)
                .orElse(null);
    }

    static List<AgentDatasetConfig> resolveDatasetConfig(AgentDefinition definition) {
        var config = definition.publishedConfig;
        if (config != null) {
            return config.datasetConfig == null || config.datasetConfig.isEmpty() ? null : config.datasetConfig;
        }
        if (definition.datasetConfig != null && !definition.datasetConfig.isEmpty()) {
            return definition.datasetConfig;
        }
        return null;
    }

    private AgentViewHelper() {
    }
}

