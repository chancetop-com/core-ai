package ai.core.server.session;

import ai.core.server.agent.AgentDefinitionStore;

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
import ai.core.server.agent.UserIdentityPrompt;
import ai.core.server.comparison.ComparisonVariantDefinitionFactory;
import ai.core.server.domain.AgentDatasetConfig;
import ai.core.server.domain.AgentDefinition;
import ai.core.server.domain.ChatSession;
import ai.core.server.domain.DatasetPermission;
import ai.core.server.domain.ToolRef;
import ai.core.server.messaging.EventPublisher;
import ai.core.server.messaging.SessionOwnershipRegistry;
import ai.core.server.messaging.TurnStateRegistry;
import ai.core.server.memory.AgentMemoryService;
import ai.core.server.memory.MemoryCapability;
import ai.core.server.memory.experiment.AgentMemoryExperimentService;
import ai.core.server.sandbox.SandboxLifecycle;
import ai.core.server.sandbox.SandboxService;
import ai.core.sandbox.Sandbox;
import ai.core.sandbox.SandboxConfig;
import ai.core.server.settings.SystemSettingsService;
import ai.core.server.systemprompt.SystemPromptService;
import ai.core.server.tool.CallerContexts;
import ai.core.server.tool.ToolRegistryService;
import ai.core.server.user.UserStore;
import ai.core.server.util.IdLists;
import ai.core.server.web.sse.SseEventBridge;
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
    private final TurnStateRegistry turnStateRegistry;
    private final SessionCompletionNotifier sessionCompletionNotifier;
    private SessionDatasetHelper datasetHelper;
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
        this.restoreHelper = new SessionRestoreHelper(chatMessageService, toolRegistryService, skillManager,
                subAgentManager, agentDefinitionStore);
    }
    public void setBackgroundTaskStore(ai.core.session.BackgroundTaskStore store) {
        contextBuilder.withBackgroundTaskStore(store);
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
        if (meta.agentId == null) {
            state.fromAgent = false;
            populateDynamicLoads(state, meta);
            return state;
        }
        if (meta.comparisonId != null) {
            var variantDefinition = comparisonVariantDefinition(meta);
            if (variantDefinition != null) {
                // a comparison session keeps running its frozen variant: the live agent may have been
                // edited or republished mid-test and variant B is by design not the live config at all
                state.fromAgent = true;
                state.agentConfig = SessionAgentSnapshotSecurity.buildSnapshot(variantDefinition);
                state.subAgentIds = IdLists.clean(variantDefinition.publishedConfig != null
                        ? variantDefinition.publishedConfig.subAgentIds : variantDefinition.subAgentIds);
                state.subAgentDispatchIds = IdLists.cleanSubset(variantDefinition.publishedConfig != null
                        ? variantDefinition.publishedConfig.subAgentDispatchIds : variantDefinition.subAgentDispatchIds,
                        state.subAgentIds);
                populateDynamicLoads(state, meta);
                return state;
            }
            logger.warn("comparison variant unavailable, rebuilding from the live agent definition, sessionId={}, comparisonId={}",
                    meta.id, meta.comparisonId);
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

    /**
     * Builds the executable definition of a comparison session's frozen variant; null (with the caller
     * logging a warning) when the comparison record is gone, so the session still rebuilds from the live
     * agent instead of going dark.
     */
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
        if (state.fromAgent && state.agentConfig == null) return null;
        var effectiveUserId = callerUserId != null && !callerUserId.isBlank() ? callerUserId : state.userId;
        SessionKnowledgeHelper.requireSessionNotSealed(effectiveUserId, chatMessageService.getSessionMeta(sessionId));
        try {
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
                return rebuildFromSnapshot(sessionId, safeState.agentConfig, safeState.userId, safeState, false);
            }
            return rebuildFromConfig(sessionId, state.config, state.userId, state);
        } catch (Exception e) {
            logger.warn("failed to rebuild session, sessionId={}, error={}", sessionId, e.getMessage());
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
                snapshot.agentId, datasetConfig, snapshot.variables, sandboxConfig, allowSandboxReattach);
        return doRebuild(params);
    }
    private InProcessAgentSession rebuildFromConfig(String sessionId, SessionConfig config, String userId, SessionState state) {
        return doRebuild(new RebuildParams(sessionId, config, null, userId, null, state,
                "default", null, null, null, true));
    }
    // the rebuilt session loses the whole memory capability unless the tools, the remember instructions and
    // the injected memories are attached again
    private PromptInject attachMemory(ToolRegistry toolRegistry, ExecutionContext context, String agentId) {
        if (!hasText(agentId)) return null;
        if (context != null) {
            MemoryCapability.attach(toolRegistry, context, agentDefinitionStore.get(agentId).orElse(null), agentMemoryService, sessionSearchService, sessionReadService);
        }
        var injectionResult = memoryExperimentService.prepareInjection(agentId);
        return injectionResult.injected ? injectionResult.promptInject : null;
    }
    private SandboxSetup setupSandboxContext(String sessionId, String userId, SandboxConfig sandboxConfig,
                                             String agentName, boolean allowSandboxReattach, String agentId) {
        var context = userId != null ? contextBuilder.build(sessionId, userId, SandboxSubagentOutputSinkFactory.of(sandboxService, sessionId)) : null;
        if (context != null) {
            var user = userStore.get(userId).orElse(null);
            context.setCaller(CallerContexts.fromUser(user));
            UserIdentityPrompt.attach(context, agentId, agentDefinitionStore, user);
        }
        var sandboxOn = context != null && sandboxService.isSandboxEnabled(sandboxConfig);
        var sessionRef = new InProcessAgentSession[1];
        if (context != null) {
            var sandbox = createOrReattachSandbox(sessionId, userId, sandboxConfig, agentName, sessionRef,
                    allowSandboxReattach);
            if (sandbox != null) context.sandbox(sandbox);
        }
        return new SandboxSetup(context, sessionRef, sandboxOn);
    }
    private Sandbox createOrReattachSandbox(String sessionId, String userId, SandboxConfig sandboxConfig, String agentName,
                                            InProcessAgentSession[] sessionRef,
                                            boolean allowSandboxReattach) {
        var sandbox = allowSandboxReattach
                ? reattachExistingSandbox(sessionId, userId, sandboxConfig, agentName, sessionRef) : null;
        if (sandbox == null) {
            sandbox = sandboxService.createSessionSandbox(sandboxConfig, sessionId, userId, agentName,
                    event -> {
                        if (sessionRef[0] != null) sessionRef[0].dispatchEvent(event);
                    });
        }
        return sandbox;
    }
    private Sandbox reattachExistingSandbox(String sessionId, String userId, SandboxConfig sandboxConfig, String agentName,
                                            InProcessAgentSession[] sessionRef) {
        var existingSandboxId = sandboxService.getSandboxId(sessionId);
        if (existingSandboxId == null) return null;
        var sandbox = sandboxService.reattachOrCreateSandbox(existingSandboxId, sandboxConfig, sessionId, userId, agentName,
                event -> {
                    if (sessionRef[0] != null) sessionRef[0].dispatchEvent(event);
                });
        if (sandbox != null) {
            logger.info("reattached to existing sandbox during rebuild, sessionId={}, sandboxId={}", sessionId, existingSandboxId);
        }
        return sandbox;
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
        var agentId = params.state != null && params.state.fromAgent && params.state.agentConfig != null ? params.state.agentConfig.agentId : null;
        var effectiveConfig = params.config != null ? params.config : new SessionConfig();
        var sandbox = setupSandboxContext(params.sessionId, params.userId, params.sandboxConfig,
                params.agentName, params.allowSandboxReattach, agentId);
        // a rebuilt chat session must not hold the request while a cold sandbox-hosted MCP downloads its
        // package; the provider retries each materialize until the server is registered
        var toolRegistry = params.toolRefs != null && !params.toolRefs.isEmpty()
                ? toolRegistryService.resolveToToolRegistryForChatSession(params.toolRefs, params.sessionId, params.userId)
                : ToolRegistryFactory.createEmpty();
        datasetHelper().addDatasetToolsToRegistry(toolRegistry, params.datasetConfig,
                hasText(agentId) ? agentId : "default", params.sessionId);
        var knowledgeScope = SessionKnowledgeHelper.attachTools(toolRegistry, effectiveConfig, params.userId, params.sessionId, agentId);
        var memoryInject = attachMemory(toolRegistry, sandbox.context, agentId);
        Map<String, Object> extraVars = null;
        if (params.datasetConfig != null && !params.datasetConfig.isEmpty()) {
            effectiveConfig.systemPrompt = datasetHelper().appendDatasetInstructions(effectiveConfig.systemPrompt, params.datasetConfig);
            extraVars = datasetHelper().buildDatasetSystemVars(params.datasetConfig);
        }
        extraVars = injectConfigVars(extraVars, params.configVars);
        logRebuildStart(params);
        var agent = subAgentManager.buildAgent(new SessionSubAgentManager.BuildAgentParams(
                effectiveConfig, toolRegistry,
                sandbox.context, params.agentName, extraVars, agentId,
                sandbox.sandboxOn ? List.of(new SandboxLifecycle(fileService, artifactSetup.createChatSessionSink(params.sessionId), publicUrlConfiguration, sandboxService.attachmentRepository())) : null,
                memoryInject, SessionSubAgentManager.channelInject(effectiveConfig)));
        agent.addLifecycle(new SessionMcpReadinessLifecycle(sandboxService, params.sessionId, eventPublisher));
        SessionKnowledgeHelper.attachLifecycle(agent, knowledgeScope);
        var session = new InProcessAgentSession(params.sessionId, agent, true, new InMemoryToolPermissionStore());
        sandbox.sessionRef[0] = session;
        session.setOnIdle(() -> renewSessionOwnership(params.sessionId));
        // Turn-state first: the key exists before RUNNING reaches other pods, and the heartbeat drops
        // it once the turn and any deferred background work stop (no terminal event required).
        if (turnStateRegistry != null) {
            session.onEvent(turnStateRegistry.listener(params.sessionId, params.userId,
                    () -> session.isTurnRunning() || session.hasDeferredWork(), session::hasDeferredWork));
        }
        session.onEvent(chatMessageService.listener(params.sessionId));
        if (sessionCompletionNotifier != null) {
            session.onEvent(sessionCompletionNotifier.listener(params.sessionId));
        }
        if (eventPublisher != null) {
            session.onEvent(new SseEventBridge(params.sessionId, eventPublisher));
        }
        restoreHelper.restoreAgentHistory(agent, params.sessionId);
        session.footprint.refresh();
        skillManager.restoreDefinitionSkills(session, params.state != null && params.state.agentConfig != null
                ? params.state.agentConfig.skillIds : null);
        restoreHelper.restoreDynamicallyLoaded(params.state, params.sessionId, session, params.userId);
        logger.info("doRebuild done, sessionId={}, elapsedMs={}", params.sessionId, System.currentTimeMillis() - start);
        return session;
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
                         SandboxConfig sandboxConfig, boolean allowSandboxReattach) {
    }
    private record SandboxSetup(ExecutionContext context, InProcessAgentSession[] sessionRef, boolean sandboxOn) {
    }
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
