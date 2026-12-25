package ai.core.server.session;

import ai.core.server.agent.AgentDefinitionStore;

import ai.core.agent.Agent;
import ai.core.agent.ExecutionContext;
import ai.core.api.server.session.SessionConfig;
import ai.core.llm.domain.ReasoningEffort;
import ai.core.media.MediaProvider;
import ai.core.prompt.PromptInject;
import ai.core.server.artifact.ChatArtifactSetup;
import ai.core.server.artifact.PublicUrlConfiguration;
import ai.core.server.apiuser.ApiUserQuotaService;
import ai.core.server.dataset.DatasetRecordService;
import ai.core.server.dataset.DatasetService;
import ai.core.server.file.FileService;
import ai.core.server.agent.AgentDependencyAccessPolicy;
import ai.core.server.comparison.ComparisonVariantDefinitionFactory;
import ai.core.server.domain.AgentDatasetConfig;
import ai.core.server.domain.AgentDefinition;
import ai.core.server.domain.ChatSession;
import ai.core.server.domain.DatasetPermission;
import ai.core.server.domain.ToolRef;
import ai.core.server.knowledge.tool.KnowledgeToolScope;
import ai.core.server.messaging.EventPublisher;
import ai.core.server.messaging.SessionOwnershipRegistry;
import ai.core.server.messaging.TurnStateRegistry;
import ai.core.server.memory.AgentMemoryService;
import ai.core.server.memory.MemoryCapability;
import ai.core.server.memory.experiment.AgentMemoryExperimentService;
import ai.core.server.sandbox.SandboxLifecycle;
import ai.core.server.sandbox.SandboxService;
import ai.core.sandbox.SandboxConfig;
import ai.core.server.settings.SystemSettingsService;
import ai.core.server.session.context.SessionContextService;
import ai.core.server.systemprompt.SystemPromptService;
import ai.core.server.tool.ToolRegistryService;
import ai.core.server.user.UserStore;
import ai.core.server.util.IdLists;
import ai.core.session.InMemoryToolPermissionStore;
import ai.core.session.InProcessAgentSession;
import ai.core.tool.registry.ToolRegistry;
import ai.core.tool.registry.ToolRegistryFactory;
import core.framework.util.Strings;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
/**
 * @author stephen
 */
public class SessionRebuildManager {
    private static String normalizeThinkingEffort(String value) {
        var effort = ReasoningEffort.fromString(value);
        return effort != null ? effort.name().toLowerCase(java.util.Locale.ROOT) : null;
    }

    private final Logger logger = LoggerFactory.getLogger(SessionRebuildManager.class);

    private final ChatMessageService chatMessageService;
    private final AgentDefinitionStore agentDefinitionStore;
    private final SessionSkillManager skillManager;
    private final SessionSubAgentManager subAgentManager;
    private final SandboxService sandboxService;
    private final ChatArtifactSetup artifactSetup;
    private final ToolRegistryService toolRegistryService;
    private final SystemPromptService systemPromptService;
    private final DatasetService datasetService;
    private final DatasetRecordService datasetRecordService;
    private final FileService fileService;
    private final PublicUrlConfiguration publicUrlConfiguration;
    private final EventPublisher eventPublisher;
    private final SessionOwnershipRegistry ownershipRegistry;
    private final SystemSettingsService systemSettingsService;
    private final UserStore userStore;
    private final AgentMemoryExperimentService memoryExperimentService;
    private final AgentMemoryService agentMemoryService;
    private final SessionSearchService sessionSearchService;
    private final SessionReadService sessionReadService;
    private final ai.core.server.comparison.AgentComparisonStore comparisonStore;
    private final SessionRestoreHelper restoreHelper;
    private final SessionContextBuilder contextBuilder;
    private final SessionRebuildSandboxHelper sandboxHelper;
    private final TurnStateRegistry turnStateRegistry;
    private final SessionCompletionNotifier sessionCompletionNotifier;
    private SessionContextService sessionContextService;
    private SessionDatasetHelper datasetHelper;
    private SessionApprovalWiring approvalWiring;
    public SessionRebuildManager(Deps deps) {
        this.chatMessageService = deps.chatMessageService;
        this.agentDefinitionStore = deps.agentDefinitionStore;
        this.skillManager = deps.skillManager;
        this.subAgentManager = deps.subAgentManager;
        this.sandboxService = deps.sandboxService;
        this.artifactSetup = deps.artifactSetup;
        this.toolRegistryService = deps.toolRegistryService;
        this.systemPromptService = deps.systemPromptService;
        this.datasetService = deps.datasetService;
        this.datasetRecordService = deps.datasetRecordService;
        this.fileService = deps.fileService;
        this.publicUrlConfiguration = deps.publicUrlConfiguration;
        this.eventPublisher = deps.eventPublisher;
        this.ownershipRegistry = deps.ownershipRegistry;
        this.systemSettingsService = deps.systemSettingsService;
        this.userStore = deps.userStore;
        this.memoryExperimentService = deps.memoryExperimentService;
        this.agentMemoryService = deps.agentMemoryService;
        this.sessionSearchService = deps.sessionSearchService;
        this.sessionReadService = deps.sessionReadService;
        this.comparisonStore = deps.comparisonStore;
        this.turnStateRegistry = deps.turnStateRegistry;
        this.sessionCompletionNotifier = deps.sessionCompletionNotifier;
        this.contextBuilder = new SessionContextBuilder(artifactSetup, fileService, publicUrlConfiguration,
                systemSettingsService, deps.mediaProvider, deps.quotaService).withDecisionProvider(deps.decisionProvider)
                .withMediaStore(deps.mediaStore).withAsyncTaskManager(deps.asyncTaskManager);
        this.sandboxHelper = new SessionRebuildSandboxHelper(contextBuilder, sandboxService, userStore, agentDefinitionStore);
        this.restoreHelper = new SessionRestoreHelper(chatMessageService, toolRegistryService, skillManager,
                subAgentManager, agentDefinitionStore);
    }
    public void setBackgroundTaskStore(ai.core.session.BackgroundTaskStore store) {
        contextBuilder.withBackgroundTaskStore(store);
    }

    public void setSessionContextService(SessionContextService sessionContextService) {
        this.sessionContextService = sessionContextService;
        this.restoreHelper.setSessionContextService(sessionContextService);
    }
    public void setSessionApprovalWiring(SessionApprovalWiring approvalWiring) {
        this.approvalWiring = approvalWiring;
    }
    private SessionDatasetHelper datasetHelper() {
        if (datasetHelper == null) datasetHelper = new SessionDatasetHelper(datasetService, datasetRecordService);
        return datasetHelper;
    }

    public SessionState buildStateFromDb(String sessionId) {
        var meta = chatMessageService.getSessionMeta(sessionId);
        if (meta == null) return null;
        var state = new SessionState();
        state.agentSnapshotSecurityVersion = SessionState.CURRENT_AGENT_SNAPSHOT_SECURITY_VERSION;
        state.sessionId = sessionId;
        state.userId = meta.userId;
        state.detachedNoTools = ChatSession.isDetachedNoTools(meta);
        state.internalAccessScope = meta.internalAccessScope;
        if (state.detachedNoTools) {
            state.fromAgent = false;
            return state;
        }
        if (meta.agentId == null) {
            state.fromAgent = false;
            populateDynamicLoads(state, meta);
            return state;
        }
        if (meta.comparisonId != null && populateComparisonState(state, meta)) {
            return state;
        }
        var definition = agentDefinitionStore.get(meta.agentId).orElse(null);
        if (definition == null) {
            throw new IllegalArgumentException("agent is unavailable");
        }
        var ownedEditable = AgentDependencyAccessPolicy.isOwnedEditable(definition, meta.userId);
        definition = AgentDependencyAccessPolicy.executableSessionAgent(definition, meta.userId);
        if (ownedEditable) skillManager.resolveAccessibleDefinitionSkills(definition, meta.userId);
        state.fromAgent = true;
        state.agentConfig = SessionAgentSnapshotSecurity.buildSnapshot(definition);
        var defaultSubAgentIds = definition.publishedConfig != null
                ? definition.publishedConfig.subAgentIds : definition.subAgentIds;
        var defaultSubAgentDispatchIds = definition.publishedConfig != null
                ? definition.publishedConfig.subAgentDispatchIds : definition.subAgentDispatchIds;
        state.subAgentIds = IdLists.clean(defaultSubAgentIds);
        state.subAgentDispatchIds = IdLists.cleanSubset(defaultSubAgentDispatchIds, state.subAgentIds);
        populateDynamicLoads(state, meta);
        return state;
    }

    private boolean populateComparisonState(SessionState state, ChatSession meta) {
        var variantDefinition = comparisonVariantDefinition(meta);
        if (variantDefinition == null) {
            logger.warn("comparison variant unavailable, rebuilding from the live agent definition, sessionId={}, comparisonId={}",
                    meta.id, meta.comparisonId);
            return false;
        }
        state.fromAgent = true;
        state.agentConfig = SessionAgentSnapshotSecurity.buildSnapshot(variantDefinition);
        state.subAgentIds = IdLists.clean(variantDefinition.publishedConfig != null
                ? variantDefinition.publishedConfig.subAgentIds : variantDefinition.subAgentIds);
        state.subAgentDispatchIds = IdLists.cleanSubset(variantDefinition.publishedConfig != null
                ? variantDefinition.publishedConfig.subAgentDispatchIds : variantDefinition.subAgentDispatchIds,
                state.subAgentIds);
        populateDynamicLoads(state, meta);
        return true;
    }

    private AgentDefinition comparisonVariantDefinition(ChatSession meta) {
        if (comparisonStore == null) return null;
        var comparison = comparisonStore.get(meta.comparisonId).orElse(null);
        var variant = comparison != null
                ? ComparisonVariantDefinitionFactory.variantOf(comparison, meta.comparisonVariant)
                : null;
        if (comparison == null || variant == null) return null;
        return ComparisonVariantDefinitionFactory.build(comparison, variant, meta.userId, systemPromptService);
    }

    private void populateDynamicLoads(SessionState state, ChatSession meta) {
        if (meta.loadedTools != null && !meta.loadedTools.isEmpty()) {
            state.tools = meta.loadedTools;
            logger.info("loaded {} tool ref(s) from DB for session {}, refs={}", meta.loadedTools.size(), meta.id, meta.loadedTools);
        }
        if (meta.loadedSkillIds != null && !meta.loadedSkillIds.isEmpty()) {
            var definitionSkillIds = new LinkedHashSet<>(IdLists.clean(
                    state.agentConfig != null ? state.agentConfig.skillIds : null));
            state.skillIds = IdLists.clean(meta.loadedSkillIds).stream()
                    .filter(id -> !definitionSkillIds.contains(id))
                    .toList();
        }
        if (meta.loadedSubAgentIds != null && !meta.loadedSubAgentIds.isEmpty()) {
            state.subAgentIds = mergeIds(state.subAgentIds, meta.loadedSubAgentIds);
        }
        SessionKnowledgeHelper.populateStateFromMeta(state, meta);
    }
    private List<String> mergeIds(List<String> first, List<String> second) {
        var merged = new LinkedHashSet<String>();
        merged.addAll(IdLists.clean(first));
        merged.addAll(IdLists.clean(second));
        return new ArrayList<>(merged);
    }
    public InProcessAgentSession rebuildSession(String sessionId, SessionState state) {
        return rebuildSession(sessionId, state, null);
    }
    public InProcessAgentSession rebuildSession(String sessionId, SessionState state, String callerUserId) {
        var meta = chatMessageService.getSessionMeta(sessionId);
        if (ChatSession.isDetachedNoTools(meta)) state.detachedNoTools = true;
        if (meta != null && meta.internalAccessScope != null) state.internalAccessScope = meta.internalAccessScope;
        if (!state.detachedNoTools && state.fromAgent && state.agentConfig == null) return null;
        var effectiveUserId = callerUserId != null && !callerUserId.isBlank() ? callerUserId : state.userId;
        SessionKnowledgeHelper.requireSessionNotSealed(effectiveUserId, meta);
        try {
            if (state.detachedNoTools) {
                return rebuildDetached(sessionId, state.config, effectiveUserId, state);
            }
            if (state.fromAgent && state.agentConfig != null && SessionAgentSnapshotSecurity.isTrusted(state)) {
                var trustedUserId = SessionAgentSnapshotSecurity.trustedUserId(state, callerUserId);
                var allowReattach = SessionAgentSnapshotSecurity.isSandboxBindingTrusted(state);
                if (!allowReattach) sandboxService.invalidateSandboxBinding(sessionId);
                return rebuildFromSnapshot(sessionId, state.agentConfig, trustedUserId, state, allowReattach);
            }
            if (state.fromAgent && state.agentConfig != null) {
                var identity = SessionAgentSnapshotSecurity.authorizeLegacyIdentity(sessionId, state,
                        callerUserId, chatMessageService);
                sandboxService.invalidateSandboxBinding(sessionId);
                var safeState = SessionAgentSnapshotSecurity.rederiveLegacyState(sessionId, identity,
                        agentDefinitionStore, skillManager);
                safeState.internalAccessScope = state.internalAccessScope;
                return rebuildFromSnapshot(sessionId, safeState.agentConfig, safeState.userId, safeState, false);
            }
            return rebuildFromConfig(sessionId, state.config, state.userId, state);
        } catch (Exception e) {
            logger.warn("failed to rebuild session, sessionId={}, error={}", sessionId, e.getMessage(), e);
            return null;
        }
    }
    private InProcessAgentSession rebuildFromSnapshot(String sessionId, SessionState.AgentConfigSnapshot snapshot,
                                                      String userId, SessionState state,
                                                      boolean allowSandboxReattach) {
        var config = new SessionConfig();
        config.systemPrompt = !Strings.isBlank(snapshot.systemPromptId) ? systemPromptService.resolveContent(snapshot.systemPromptId) : snapshot.systemPrompt;
        config.model = snapshot.model;
        config.multiModalModel = snapshot.multiModalModel;
        config.preferCaptionPath = snapshot.preferCaptionPath;
        config.temperature = snapshot.temperature;
        config.reasoningEffort = normalizeThinkingEffort(snapshot.thinkingEffort);
        config.maxTurns = snapshot.maxTurns;
        SessionKnowledgeHelper.applySnapshotKnowledge(config, state, snapshot.knowledgeConfig);
        List<AgentDatasetConfig> datasetConfig;
        if (state != null && state.config != null && state.config.datasetConfigs != null && !state.config.datasetConfigs.isEmpty()) {
            datasetConfig = state.config.datasetConfigs.stream().map(entry -> {
                var dc = new AgentDatasetConfig();
                dc.datasetId = entry.datasetId;
                dc.permission = DatasetPermission.valueOf(entry.permission);
                dc.isOutput = entry.isOutput;
                return dc;
            }).toList();
            config.datasetConfigs = state.config.datasetConfigs;
        } else if (state != null && state.config != null && hasText(state.config.datasetId)) {
            config.datasetId = state.config.datasetId;
            datasetConfig = List.of(createConfig(state.config.datasetId, DatasetPermission.READ));
        } else {
            config.datasetId = findOutputDatasetId(snapshot.datasetConfig);
            datasetConfig = snapshot.datasetConfig;
        }
        var sandboxConfig = snapshot.sandboxConfig != null
                ? sandboxService.getEffectiveConfig(snapshot.sandboxConfig) : null;
        var params = new RebuildParams(sessionId, config, snapshot.tools, userId, snapshot.agentName, state,
                snapshot.agentId, datasetConfig, snapshot.variables, sandboxConfig, allowSandboxReattach, false);
        return doRebuild(params);
    }
    private InProcessAgentSession rebuildFromConfig(String sessionId, SessionConfig config, String userId, SessionState state) {
        return doRebuild(new RebuildParams(sessionId, config, null, userId, null, state,
                "default", null, null, null, true, false));
    }
    private InProcessAgentSession rebuildDetached(String sessionId, SessionConfig config, String userId, SessionState state) {
        var detachedConfig = new SessionConfig();
        if (config != null) {
            detachedConfig.model = config.model;
            detachedConfig.temperature = config.temperature;
            detachedConfig.reasoningEffort = config.reasoningEffort;
            detachedConfig.maxTurns = config.maxTurns;
        }
        return doRebuild(new RebuildParams(sessionId, detachedConfig, null, userId, null, state,
                null, null, null, null, false, true));
    }
    private PromptInject attachMemory(ToolRegistry toolRegistry, ExecutionContext context, String agentId) {
        if (!hasText(agentId)) return null;
        if (context != null) {
            MemoryCapability.attach(toolRegistry, context, agentDefinitionStore.get(agentId).orElse(null), agentMemoryService, sessionSearchService, sessionReadService);
        }
        var injectionResult = memoryExperimentService.prepareInjection(agentId);
        return injectionResult.injected ? injectionResult.promptInject : null;
    }
    private Map<String, Object> injectConfigVars(Map<String, Object> extraVars, Map<String, String> configVars) {
        if (configVars == null || configVars.isEmpty()) return extraVars;
        var result = extraVars != null ? extraVars : new HashMap<String, Object>();
        for (var entry : configVars.entrySet()) {
            if (entry.getKey() != null && entry.getValue() != null) result.put(entry.getKey(), entry.getValue());
        }
        return result;
    }
    private InProcessAgentSession doRebuild(RebuildParams params) {
        var start = System.currentTimeMillis();
        var agentId = !params.detachedNoTools && params.state != null && params.state.fromAgent && params.state.agentConfig != null
                ? params.state.agentConfig.agentId : null;
        var effectiveConfig = params.config != null ? params.config : new SessionConfig();
        var sandbox = sandboxHelper.setup(params, agentId);
        var toolRegistry = !params.detachedNoTools && params.toolRefs != null && !params.toolRefs.isEmpty()
                ? toolRegistryService.resolveToToolRegistryForChatSession(params.toolRefs, params.sessionId, params.userId)
                : ToolRegistryFactory.createEmpty();
        KnowledgeToolScope knowledgeScope = null;
        PromptInject memoryInject = null;
        Map<String, Object> extraVars = null;
        if (!params.detachedNoTools) {
            datasetHelper().addDatasetToolsToRegistry(toolRegistry, params.datasetConfig,
                    hasText(agentId) ? agentId : "default", params.sessionId);
            knowledgeScope = SessionKnowledgeHelper.attachTools(toolRegistry, effectiveConfig, params.userId, params.sessionId, agentId);
            memoryInject = attachMemory(toolRegistry, sandbox.context(), agentId);
            if (params.datasetConfig != null && !params.datasetConfig.isEmpty()) {
                effectiveConfig.systemPrompt = datasetHelper().appendDatasetInstructions(effectiveConfig.systemPrompt, params.datasetConfig);
                extraVars = datasetHelper().buildDatasetSystemVars(params.datasetConfig);
            }
            extraVars = injectConfigVars(extraVars, params.configVars);
        }
        logRebuildStart(params);
        var agent = subAgentManager.buildAgent(new SessionSubAgentManager.BuildAgentParams(
                effectiveConfig, toolRegistry, sandbox.context(), params.agentName, extraVars, agentId,
                sandbox.sandboxOn() ? List.of(new SandboxLifecycle(fileService, artifactSetup.createChatSessionSink(params.sessionId), publicUrlConfiguration, sandboxService.attachmentRepository())) : null,
                memoryInject, SessionSubAgentManager.channelInject(effectiveConfig)));
        if (!params.detachedNoTools) {
            agent.addLifecycle(new SessionMcpReadinessLifecycle(sandboxService, params.sessionId, eventPublisher));
            SessionKnowledgeHelper.attachLifecycle(agent, knowledgeScope);
        }
        var session = new InProcessAgentSession(params.sessionId, agent, true, new InMemoryToolPermissionStore());
        try {
            wireAndRestoreSession(params, sandbox, agent, session);
            logger.info("doRebuild done, sessionId={}, elapsedMs={}", params.sessionId, System.currentTimeMillis() - start);
            return session;
        } catch (RuntimeException | Error e) {
            session.close();
            throw e;
        }
    }

    private void wireAndRestoreSession(RebuildParams params, SessionRebuildSandboxHelper.SandboxSetup sandbox,
                                       Agent agent, InProcessAgentSession session) {
        sandbox.sessionRef()[0] = session;
        session.setOnIdle(() -> renewSessionOwnership(params.sessionId));
        var contextRecorder = SessionEventListenerWiring.attach(session, params.sessionId, params.userId,
                new SessionEventListenerWiring.Deps(turnStateRegistry, chatMessageService,
                        sessionCompletionNotifier, eventPublisher, sessionContextService));
        var restored = restoreHelper.restoreAgentHistory(agent, params.sessionId);
        if (contextRecorder != null && restored.isPresent()) contextRecorder.seedRestoredMessages(restored.get());
        session.footprint.refresh();
        if (!params.detachedNoTools) {
            skillManager.restoreDefinitionSkills(session, params.state != null && params.state.agentConfig != null
                    ? params.state.agentConfig.skillIds : null);
            restoreHelper.restoreDynamicallyLoaded(params.state, params.sessionId, session, params.userId);
            if (approvalWiring != null) {
                var agentId = params.state != null && params.state.agentConfig != null ? params.state.agentConfig.agentId : null;
                approvalWiring.attachOnRebuild(session, params.sessionId, params.userId, agentId,
                        params.toolRefs, params.state != null ? params.state.tools : null);
            }
        }
    }
    private void logRebuildStart(RebuildParams params) {
        var baseToolRefCount = params.toolRefs != null ? params.toolRefs.size() : 0;
        var skillCount = params.state != null && params.state.skillIds != null ? params.state.skillIds.size() : 0;
        var subAgentCount = params.state != null && params.state.subAgentIds != null ? params.state.subAgentIds.size() : 0;
        var dynamicToolCount = params.state != null && params.state.tools != null ? params.state.tools.size() : 0;
        logger.info("doRebuild start, sessionId={}, fromAgent={}, baseToolRefs={}, dynamicTools={}, skills={}, subAgents={}",
                params.sessionId, params.state != null && params.state.fromAgent, baseToolRefCount, dynamicToolCount, skillCount, subAgentCount);
    }
    private void renewSessionOwnership(String sessionId) {
        if (ownershipRegistry != null) {
            ownershipRegistry.claimOrRenew(sessionId);
        }
    }
    private AgentDatasetConfig createConfig(String datasetId, DatasetPermission permission) {
        var c = new AgentDatasetConfig();
        c.datasetId = datasetId;
        c.permission = permission;
        return c;
    }
    private boolean hasText(String value) {
        return value != null && !value.isBlank();
    }
    private String findOutputDatasetId(List<AgentDatasetConfig> configs) {
        if (configs == null) return null;
        return configs.stream()
                .filter(c -> c.isOutput != null && c.isOutput)
                .findFirst()
                .map(c -> c.datasetId)
                .orElse(null);
    }
    record RebuildParams(String sessionId, SessionConfig config, List<ToolRef> toolRefs, String userId,
                         String agentName, SessionState state, String datasetAgentId,
                         List<AgentDatasetConfig> datasetConfig, Map<String, String> configVars,
                         SandboxConfig sandboxConfig, boolean allowSandboxReattach, boolean detachedNoTools) { }
    public record Deps(ChatMessageService chatMessageService, AgentDefinitionStore agentDefinitionStore,
                        SessionSkillManager skillManager, SessionSubAgentManager subAgentManager,
                        SandboxService sandboxService, ChatArtifactSetup artifactSetup,
                        ToolRegistryService toolRegistryService, SystemPromptService systemPromptService,
                        DatasetService datasetService, DatasetRecordService datasetRecordService,
                        FileService fileService, PublicUrlConfiguration publicUrlConfiguration,
                        EventPublisher eventPublisher, SessionOwnershipRegistry ownershipRegistry,
                        SystemSettingsService systemSettingsService, UserStore userStore,
                        AgentMemoryExperimentService memoryExperimentService, AgentMemoryService agentMemoryService,
                        SessionSearchService sessionSearchService, MediaProvider mediaProvider,
                        ai.core.decision.DecisionProvider decisionProvider, ApiUserQuotaService quotaService,
                        TurnStateRegistry turnStateRegistry, ai.core.tool.ToolCallAsyncTaskManager asyncTaskManager,
                        SessionCompletionNotifier sessionCompletionNotifier, SessionReadService sessionReadService,
                        ai.core.server.comparison.AgentComparisonStore comparisonStore,
                        ai.core.media.SessionMediaStore mediaStore) {
    }
}
