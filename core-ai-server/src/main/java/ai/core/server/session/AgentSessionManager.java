package ai.core.server.session;

import ai.core.server.agent.AgentDefinitionStore;
import ai.core.agent.Agent;
import ai.core.api.server.session.SessionConfig;
import ai.core.server.apiuser.ApiUserQuotaService;
import ai.core.server.apiuser.PermissionService;
import ai.core.server.artifact.ChatArtifactSetup;
import ai.core.server.artifact.PublicUrlConfiguration;
import ai.core.server.dataset.DatasetRecordService;
import ai.core.server.dataset.DatasetService;
import ai.core.server.file.FileService;
import ai.core.server.agent.AgentDependencyAccessPolicy;
import ai.core.server.agent.SubAgentAssembler;
import ai.core.server.agent.AssistantBehaviorPrompt;
import ai.core.server.agent.UserIdentityPrompt;
import ai.core.server.domain.AgentDatasetConfig;
import ai.core.server.domain.AgentDefinition;
import ai.core.server.domain.ToolRef;
import ai.core.server.user.UserStore;
import ai.core.server.messaging.EventPublisher;
import ai.core.server.messaging.SessionOwnershipRegistry;
import ai.core.server.messaging.TurnStateRegistry;
import ai.core.server.sandbox.SandboxLifecycle;
import ai.core.server.sandbox.SandboxService;
import ai.core.server.skill.ScopedSkillProvider;
import ai.core.server.skill.SkillArchiveBuilder;
import ai.core.server.skill.SkillSdkCapabilityResolver;
import ai.core.server.skill.SkillService;
import ai.core.server.skill.telemetry.SkillTelemetryBuffer;
import ai.core.server.skill.telemetry.SkillTelemetryService;
import ai.core.server.skillhub.SkillCatalogService;
import ai.core.server.skillhub.SkillHubAccessPolicy;
import ai.core.server.settings.SystemSettingsService;
import ai.core.server.session.context.SessionContextService;
import ai.core.server.systemprompt.SystemPromptService;
import ai.core.server.tool.CallerContexts;
import ai.core.server.tool.ToolRegistryService;
import ai.core.server.util.IdLists;
import ai.core.server.workspace.WorkspacePolicy;
import ai.core.server.channel.ChannelRegistry;
import ai.core.server.web.sse.SessionChannelService;
import ai.core.server.memory.AgentMemoryService;
import ai.core.server.memory.MemoryCapability;
import ai.core.server.memory.experiment.AgentMemoryExperimentService;
import ai.core.session.InMemoryToolPermissionStore;
import ai.core.session.InProcessAgentSession;
import core.framework.inject.Inject;
import core.framework.web.exception.ForbiddenException;
import core.framework.web.exception.NotFoundException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/**
 * @author stephen
 */
public class AgentSessionManager {
    private final Logger logger = LoggerFactory.getLogger(AgentSessionManager.class);
    private final ConcurrentMap<String, InProcessAgentSession> sessions = new ConcurrentHashMap<>();
    private final ConcurrentMap<String, Long> sessionLastActivity = new ConcurrentHashMap<>();
    public final SessionRuntimeStats runtimeStats = new SessionRuntimeStats(sessions, sessionLastActivity);
    @Inject ToolRegistryService toolRegistryService;
    @Inject PermissionService permissionService;
    @Inject ScopedSkillProvider scopedSkillProvider;
    @Inject AgentDefinitionStore agentDefinitionStore;
    @Inject UserStore userStore;
    @Inject SkillService skillService;
    @Inject SkillTelemetryBuffer skillTelemetryBuffer;
    @Inject SkillTelemetryService skillTelemetryService;
    @Inject SkillCatalogService skillCatalogService;
    @Inject SkillHubAccessPolicy skillHubAccessPolicy;
    @Inject ChatMessageService chatMessageService;
    @Inject SessionRegistry sessionRegistry;
    @Inject SessionChannelService sessionChannelService;
    @Inject SandboxService sandboxService;
    @Inject SystemPromptService systemPromptService;
    @Inject SkillArchiveBuilder skillArchiveBuilder;
    @Inject ChatArtifactSetup artifactSetup;
    @Inject DatasetService datasetService;
    @Inject DatasetRecordService datasetRecordService;
    @Inject FileService fileService;
    @Inject PublicUrlConfiguration publicUrlConfiguration;
    @Inject EventPublisher eventPublisher;
    @Inject SessionOwnershipRegistry ownershipRegistry;
    @Inject TurnStateRegistry turnStateRegistry;
    @Inject ChannelRegistry channelRegistry;
    @Inject SubAgentAssembler subAgentAssembler;
    @Inject AgentMemoryExperimentService memoryExperimentService;
    @Inject SystemSettingsService systemSettingsService;
    @Inject SessionAgentHelper sessionAgentHelper;
    @Inject ApiUserQuotaService apiUserQuotaService;
    @Inject ai.core.schedule.ScheduledTaskStore scheduledTaskStore;
    @Inject ai.core.server.asynctask.AsyncToolTaskService asyncToolTaskService;
    @Inject SessionActivityRegistry sessionActivityRegistry;
    @Inject AgentMemoryService agentMemoryService;
    @Inject SessionSearchService sessionSearchService;
    @Inject SessionReadService sessionReadService;
    @Inject SessionCompletionNotifier sessionCompletionNotifier;
    @Inject ai.core.server.media.BlobSessionMediaStore sessionMediaStore;
    @Inject SessionContextService sessionContextService;

    private SessionSkillManager skillManager;
    private SessionSubAgentManager subAgentManager;
    private SessionRebuildManager rebuildManager;
    private SessionDatasetHelper datasetHelper;
    private SessionApprovalWiring approvalWiring;
    // per-user live-session budget (Redis, cross-replica): assigned by RuntimeGovernanceModule
    public UserSessionBudget userSessionBudget;
    public void setSessionApprovalWiring(SessionApprovalWiring wiring) {
        this.approvalWiring = wiring;
        if (rebuildManager != null) rebuildManager.setSessionApprovalWiring(wiring);
    }
    private SessionSkillManager skillManager() {
        if (skillManager == null) {
            skillManager = new SessionSkillManager(skillService, scopedSkillProvider, skillArchiveBuilder, chatMessageService);
            skillManager.setCapabilityResolver(new SkillSdkCapabilityResolver(toolRegistryService, permissionService, agentDefinitionStore));
            skillManager.setTelemetryBuffer(skillTelemetryBuffer);
            skillManager.setTelemetryService(skillTelemetryService);
            skillManager.setCatalogService(skillCatalogService);
            skillManager.setAccessPolicy(skillHubAccessPolicy);
        }
        return skillManager;
    }
    private SessionSubAgentManager subAgentManager() {
        if (subAgentManager == null) subAgentManager = new SessionSubAgentManager(chatMessageService, subAgentAssembler);
        return subAgentManager;
    }
    private SessionRebuildManager rebuildManager() {
        if (rebuildManager == null) {
            rebuildManager = new SessionRebuildManager(new SessionRebuildManager.Deps(chatMessageService, agentDefinitionStore, skillManager(), subAgentManager(), sandboxService,
                    artifactSetup, toolRegistryService, systemPromptService, datasetService, datasetRecordService, fileService, publicUrlConfiguration, eventPublisher,
                    ownershipRegistry, systemSettingsService, userStore, memoryExperimentService, agentMemoryService, sessionSearchService, sessionAgentHelper.mediaProvider, sessionAgentHelper.decisionProvider, apiUserQuotaService, turnStateRegistry, asyncTaskManager(), sessionCompletionNotifier, sessionReadService, sessionAgentHelper.agentComparisonStore, sessionMediaStore));
            rebuildManager.setBackgroundTaskStore(backgroundTaskStore());
            rebuildManager.setSessionContextService(sessionContextService);
            rebuildManager.setSessionApprovalWiring(approvalWiring);
        }
        return rebuildManager;
    }
    private ai.core.tool.ToolCallAsyncTaskManager asyncTaskManager() {
        return asyncToolTaskService == null ? null : asyncToolTaskService.manager();
    }
    private ai.core.session.BackgroundTaskStore backgroundTaskStore() {
        return asyncToolTaskService == null ? null : asyncToolTaskService.backgroundTaskStore();
    }
    private SessionDatasetHelper datasetHelper() {
        if (datasetHelper == null) datasetHelper = new SessionDatasetHelper(datasetService, datasetRecordService);
        return datasetHelper;
    }
    public void touchActivity(String sessionId) {
        sessionLastActivity.put(sessionId, System.currentTimeMillis());
        sandboxService.renewSandbox(sessionId);
    }
    public String createSession(SessionConfig config, String userId, String source) {
        return createSession(config, userId, source, null);
    }
    public String createSession(SessionConfig config, String userId, String source, String apiKeyId) {
        if (userSessionBudget != null) userSessionBudget.acquire(userId);
        var effectiveConfig = config != null ? config : new SessionConfig();
        var sessionId = UUID.randomUUID().toString();
        var context = new SessionContextBuilder(artifactSetup, fileService, publicUrlConfiguration, systemSettingsService, sessionAgentHelper.mediaProvider, apiUserQuotaService).withDecisionProvider(sessionAgentHelper.decisionProvider).withMediaStore(sessionMediaStore).withAsyncTaskManager(asyncTaskManager()).withBackgroundTaskStore(backgroundTaskStore()).build(sessionId, userId, SandboxSubagentOutputSinkFactory.of(sandboxService, sessionId));
        CallerContexts.attach(context, userStore, userId);
        var sandboxOn = sandboxService.isSandboxEnabled(null);
        var toolRegistry = datasetHelper().buildSessionToolRegistry(effectiveConfig, sessionId, scheduledTaskStore);
        var knowledgeScope = SessionKnowledgeHelper.attachTools(toolRegistry, effectiveConfig, userId, sessionId, null);
        var sessionDatasetConfig = datasetHelper().sessionDatasetConfig(effectiveConfig);
        var sessionKnowledgeConfig = SessionKnowledgeHelper.resolveFromConfig(effectiveConfig);
        SessionKnowledgeHelper.validateSessionMount(userId, source, sessionKnowledgeConfig);
        var extraVars = datasetHelper().buildExtraVars(effectiveConfig, sessionDatasetConfig);
        var agent = subAgentManager().buildAgent(new SessionSubAgentManager.BuildAgentParams(
                effectiveConfig, toolRegistry, context, null, extraVars, null,
                sandboxOn ? List.of(new SandboxLifecycle(fileService, artifactSetup.createChatSessionSink(sessionId), publicUrlConfiguration, sandboxService.attachmentRepository())) : null,
                null, SessionSubAgentManager.channelInject(effectiveConfig)));
        SessionKnowledgeHelper.attachLifecycle(agent, knowledgeScope);
        var session = new InProcessAgentSession(sessionId, agent, true, new InMemoryToolPermissionStore());
        if (approvalWiring != null) approvalWiring.attachForAdHocSession(session, sessionId, userId);
        session.setOnIdle(() -> onSessionHeartbeat(sessionId, session));
        SessionEventListenerWiring.attach(session, sessionId, userId, new SessionEventListenerWiring.Deps(turnStateRegistry, chatMessageService, sessionCompletionNotifier, eventPublisher, sessionContextService));
        claimForStartup(sessionId, userId);
        var registration = new SessionRegistry.SessionRegistration(sessionId, userId, null, source, null, apiKeyId, sessionDatasetConfig, sessionKnowledgeConfig.isEmpty() ? null : sessionKnowledgeConfig);
        var sandbox = SessionStartupSteps.registerAndRun(registration, sessionRegistry, () -> abortStartup(sessionId, userId),
                () -> sandboxService.createSessionSandbox(null, sessionId, userId, session::dispatchEvent));
        if (sandbox != null) context.sandbox(sandbox);
        exposeSession(session, sessionId);
        return sessionId;
    }
    public SessionCreationResult createSessionFromAgent(AgentDefinition definition, SessionConfig overrides, String userId) {
        return createSessionFromAgent(definition, overrides, userId, "chat", null);
    }
    public SessionCreationResult createSessionFromAgent(AgentDefinition definition, SessionConfig overrides, String userId, String source) {
        return createSessionFromAgent(definition, overrides, userId, source, null);
    }
    public SessionCreationResult createSessionFromAgent(AgentDefinition definition, SessionConfig overrides, String userId, String source, String apiKeyId) {
        if (userSessionBudget != null) userSessionBudget.acquire(userId);
        var ownedEditable = AgentDependencyAccessPolicy.isOwnedEditable(definition, userId);
        var executableDefinition = AgentDependencyAccessPolicy.executableSessionAgent(definition, userId);
        var resolvedDefinitionSkills = skillManager().resolveDefinitionSkills(executableDefinition, userId, ownedEditable);
        var config = subAgentManager().toSessionConfig(executableDefinition);
        if (overrides != null) {
            if (overrides.model != null) config.model = overrides.model;
            if (overrides.multiModalModel != null) config.multiModalModel = overrides.multiModalModel;
            if (overrides.temperature != null) config.temperature = overrides.temperature;
            if (overrides.reasoningEffort != null) config.reasoningEffort = overrides.reasoningEffort;
            if (overrides.systemPrompt != null) config.systemPrompt = overrides.systemPrompt;
            if (overrides.maxTurns != null) config.maxTurns = overrides.maxTurns;
            if (overrides.channelType != null) config.channelType = overrides.channelType;
        }
        var sessionId = UUID.randomUUID().toString();
        var datasetConfig = sessionAgentHelper.resolveDatasetConfig(executableDefinition, config, overrides);
        var knowledgeConfig = SessionKnowledgeHelper.mergeSessionKnowledge(executableDefinition, config, overrides);
        SessionKnowledgeHelper.validateSessionMount(userId, source, knowledgeConfig);
        var registration = new SessionRegistry.SessionRegistration(sessionId, userId, executableDefinition.id, source, null, apiKeyId, datasetConfig, knowledgeConfig.isEmpty() ? null : knowledgeConfig);
        claimForStartup(sessionId, userId);
        var buildResult = SessionStartupSteps.registerAndRun(registration, WorkspacePolicy.of(executableDefinition.sandboxConfig, sandboxService),
                sessionRegistry, () -> abortStartup(sessionId, userId), () -> buildAgentForDefinition(executableDefinition, sessionId, userId, config, datasetConfig));
        var session = new InProcessAgentSession(sessionId, buildResult.agent, true, new InMemoryToolPermissionStore());
        if (approvalWiring != null) approvalWiring.attachForAgentSession(session, executableDefinition, sessionId, userId);
        buildResult.sessionRef[0] = session;
        session.setOnIdle(() -> onSessionHeartbeat(sessionId, session));
        SessionEventListenerWiring.attach(session, sessionId, userId, new SessionEventListenerWiring.Deps(turnStateRegistry, chatMessageService, sessionCompletionNotifier, eventPublisher, sessionContextService));
        exposeSession(session, sessionId);
        var executableConfig = executableDefinition.publishedConfig;
        var loadedSkillIds = executableConfig != null ? executableConfig.skillIds : executableDefinition.skillIds;
        var loadedSubAgentIds = executableConfig != null ? executableConfig.subAgentIds : executableDefinition.subAgentIds;
        try {
            skillManager().loadDefinitionSkills(session, executableDefinition, resolvedDefinitionSkills);
            subAgentManager().loadSubAgentsFromDefinition(session, executableDefinition, userId);
        } catch (RuntimeException | Error e) {
            abortSessionCreation(sessionId);
            throw e;
        }
        return new SessionCreationResult(sessionId, IdLists.clean(loadedSubAgentIds), IdLists.clean(loadedSkillIds), executableDefinition);
    }

    private AgentBuildResult buildAgentForDefinition(AgentDefinition definition, String sessionId, String userId,
                                                      SessionConfig config, List<AgentDatasetConfig> datasetConfig) {
        var sandboxConfig = sandboxService.getEffectiveConfig(definition);
        var sandboxOn = sandboxService.isSandboxEnabled(sandboxConfig);
        var sessionRef = new InProcessAgentSession[1];
        var sandbox2 = sandboxService.createSessionSandbox(sandboxConfig, sessionId, userId, definition.name, event -> {
            if (sessionRef[0] != null) sessionRef[0].dispatchEvent(event);
        });
        var toolRegistry = subAgentManager().resolveTopLevelToolsToRegistry(definition, sessionId, userId);
        datasetHelper().addDatasetToolsToRegistry(toolRegistry, datasetConfig, definition.id, sessionId);
        var knowledgeScope = SessionKnowledgeHelper.attachTools(toolRegistry, config, userId, sessionId, definition.id);
        var extraVars = datasetHelper().buildExtraVars(config, datasetConfig);
        var context = new SessionContextBuilder(artifactSetup, fileService, publicUrlConfiguration, systemSettingsService, sessionAgentHelper.mediaProvider, apiUserQuotaService).withDecisionProvider(sessionAgentHelper.decisionProvider).withMediaStore(sessionMediaStore).withAsyncTaskManager(asyncTaskManager()).withBackgroundTaskStore(backgroundTaskStore()).build(sessionId, userId, SandboxSubagentOutputSinkFactory.of(sandboxService, sessionId));
        var caller = CallerContexts.attach(context, userStore, userId);
        if (sandbox2 != null) context.sandbox(sandbox2);
        UserIdentityPrompt.attach(context, definition, caller);
        AssistantBehaviorPrompt.attach(context, definition);
        MemoryCapability.attach(toolRegistry, context, definition, agentMemoryService, sessionSearchService, sessionReadService);

        var memoryInject = memoryExperimentService.prepareAndRecord(definition.id, sessionId, "session:" + sessionId);

        var agent = subAgentManager().buildAgent(new SessionSubAgentManager.BuildAgentParams(
                config, toolRegistry, context, definition.name, extraVars, definition.id,
                sandboxOn ? List.of(new SandboxLifecycle(fileService, artifactSetup.createChatSessionSink(sessionId), publicUrlConfiguration, sandboxService.attachmentRepository())) : null,
                memoryInject, SessionSubAgentManager.channelInject(config)));
        agent.addLifecycle(new SessionMcpReadinessLifecycle(sandboxService, sessionId, eventPublisher));
        SessionKnowledgeHelper.attachLifecycle(agent, knowledgeScope);
        return new AgentBuildResult(agent, sessionRef);
    }
    private void claimForStartup(String sessionId, String userId) {
        try {
            touchActivity(sessionId);
            if (sessionAgentHelper.claimOwnership(sessionId)) return;
        } catch (RuntimeException | Error e) {
            abortStartup(sessionId, userId);
            throw e;
        }
        abortStartup(sessionId, userId);
        throw new IllegalStateException("failed to claim session ownership, sessionId=" + sessionId);
    }

    private void exposeSession(InProcessAgentSession session, String sessionId) {
        var previous = sessions.put(sessionId, session);
        if (previous == null) runtimeStats.onCreated(sessionId);
    }
    private void abortStartup(String sessionId, String userId) {
        if (userSessionBudget != null) userSessionBudget.release(userId);
        abortSessionCreation(sessionId);
    }
    // Called while idle and every few seconds during a turn: the activity touch keeps cleanupIdleSessions from closing a working session.
    void onSessionHeartbeat(String sessionId, InProcessAgentSession session) {
        sessionAgentHelper.renewSessionOwnership(sessionId);
        if (hasActiveWork(sessionId, session)) touchActivity(sessionId);
    }

    boolean hasActiveWork(String sessionId, InProcessAgentSession session) {
        if (session != null && (session.isTurnRunning() || session.hasDeferredWork())) return true;
        return asyncToolTaskService != null && asyncToolTaskService.hasOpenSandboxTask(sessionId);
    }
    public InProcessAgentSession getSession(String sessionId) {
        return getSession(sessionId, null);
    }
    public InProcessAgentSession getSession(String sessionId, SessionState state) {
        return getSession(sessionId, state, null);
    }
    public InProcessAgentSession getSession(String sessionId, SessionState state, String callerUserId) {
        var session = sessions.get(sessionId);
        if (session != null) {
            if (callerUserId != null && !callerUserId.isBlank()) requireSessionCaller(sessionId, callerUserId);
            touchActivity(sessionId);
            return session;
        }
        if (ownershipRegistry != null) {
            var owner = ownershipRegistry.getOwner(sessionId);
            if (owner != null && !ownershipRegistry.isOwner(sessionId)) {
                logger.info("session owned by another pod, not rebuilding locally, sessionId={}, owner={}", sessionId, owner);
                throw new NotFoundException("session not found locally, sessionId=" + sessionId + ", owner=" + owner);
            }
        }
        var effectiveState = state != null ? state : rebuildManager().buildStateFromDb(sessionId);
        if (effectiveState == null) {
            throw new NotFoundException("session not found, sessionId=" + sessionId);
        }
        var built = sessions.computeIfAbsent(sessionId, id -> SessionRebuildClaimer.rebuildAndClaim(id, effectiveState,
                callerUserId, new SessionRebuildClaimer.Deps(userSessionBudget, rebuildManager(), sessionAgentHelper,
                        runtimeStats, this::onSessionHeartbeat)));
        if (built == null) {
            throw new NotFoundException("session not found, sessionId=" + sessionId);
        }
        if (callerUserId != null && !callerUserId.isBlank()) requireSessionCaller(sessionId, callerUserId);
        touchActivity(sessionId);
        return built;
    }
    public InProcessAgentSession getSessionForAgentCaller(String sessionId, String agentId, String callerUserId) {
        requireSessionOwner(sessionId, callerUserId);
        SessionKnowledgeHelper.requireNoKnowledgeOnSession(sessionRegistry.get(sessionId));
        String sessionAgentId = sessionRegistry.requireAgentId(sessionId);
        if (agentId == null || agentId.isBlank() || !agentId.equals(sessionAgentId)) throw new ForbiddenException("session is unavailable");
        return getSession(sessionId);
    }
    public void requireSessionOwner(String sessionId, String callerUserId) {
        String ownerUserId = sessionRegistry.requireUserId(sessionId);
        if (callerUserId == null || callerUserId.isBlank() || !callerUserId.equals(ownerUserId)) {
            throw new ForbiddenException("session is unavailable");
        }
    }
    public String sessionAgentId(String sessionId) {
        return sessionRegistry.requireAgentId(sessionId);
    }
    public boolean hasLocalSession(String sessionId) {
        return sessions.containsKey(sessionId);
    }
    public int activeSessionCount() {
        return sessions.size();
    }
    public void touchSession(String sessionId) {
        if (ownershipRegistry != null) ownershipRegistry.claimOrRenew(sessionId);
    }
    public void closeSession(String sessionId) {
        cleanupRuntime(sessionId);
    }
    public void abortSessionCreation(String sessionId) {
        cleanupRuntime(sessionId);
        sessionRegistry.softDelete(null, sessionId);
    }

    private void cleanupRuntime(String sessionId) {
        var session = sessions.remove(sessionId);
        runtimeStats.onClosed(sessionId, session != null);
        if (session != null && userSessionBudget != null) userSessionBudget.release(session.agent().getExecutionContext().getUserId());
        // close() aborts an in-flight turn and lets its terminal event flush first, so listeners still see the reply.
        if (session != null) session.close();
        // the turn key must never outlive the runtime that owns it
        if (turnStateRegistry != null) turnStateRegistry.clear(sessionId);
        chatMessageService.flushPendingTurn(sessionId);
        skillManager().removeSkillState(sessionId);
        sessionLastActivity.remove(sessionId);
        sandboxService.captureBeforeRelease(sessionId);
        sandboxService.releaseSandbox(sessionId);
        chatMessageService.onSessionClosed(sessionId);
        sessionChannelService.close(sessionId);
        if (channelRegistry != null) channelRegistry.removeSessionBridge(sessionId);
        sessionAgentHelper.releaseOwnership(sessionId);
    }

    public int cleanupIdleSessions(Duration maxIdle) {
        var threshold = System.currentTimeMillis() - maxIdle.toMillis();
        var closed = 0;
        for (var entry : sessionLastActivity.entrySet()) {
            var sessionId = entry.getKey();
            if (entry.getValue() >= threshold) continue;
            if (ownershipRegistry != null && !ownershipRegistry.isOwner(sessionId)) {
                sessionLastActivity.remove(sessionId);
                continue;
            }
            if (hasActiveWork(sessionId, sessions.get(sessionId))) {
                touchActivity(sessionId);
                if (ownershipRegistry != null) ownershipRegistry.claimOrRenew(sessionId);
                continue;
            }
            var durableActivity = sessionActivityRegistry != null ? sessionActivityRegistry.lastActivity(sessionId) : 0L;
            if (durableActivity >= threshold) { // cross-pod terminal activity keeps this session alive; treat it as local.
                sessionLastActivity.put(sessionId, durableActivity);
                sandboxService.renewSandbox(sessionId);
            } else try {
                    logger.info("closing idle session, sessionId={}, idleMs={}", sessionId, System.currentTimeMillis() - entry.getValue());
                    closeSession(sessionId);
                    runtimeStats.onIdleEvicted();
                    closed++;
                } catch (Exception e) {
                    logger.warn("failed to close idle session, sessionId={}", sessionId, e);
                }
        }
        return closed;
    }
    public List<ToolRef> loadToolRefs(String sessionId, List<ToolRef> toolRefs, String callerUserId) {
        requireSessionCaller(sessionId, callerUserId);
        sessionRegistry.requireMutableTools(sessionId);
        var session = getSession(sessionId);
        var tools = toolRegistryService.resolveToolRefs(toolRefs, sessionId, callerUserId);
        if (tools.isEmpty()) throw new NotFoundException("no tools found for refs: " + toolRefs);
        session.loadTools(tools);
        chatMessageService.addLoadedTools(sessionId, toolRefs);
        if (approvalWiring != null) approvalWiring.refreshPolicyAfterDynamicLoad(session, sessionId, toolRefs);
        return toolRefs;
    }
    public List<String> unloadSkills(String sessionId, List<String> skillIds, String callerUserId) {
        requireSessionCaller(sessionId, callerUserId);
        sessionRegistry.requireMutableTools(sessionId);
        return skillManager().unloadSkills(sessionId, skillIds, callerUserId);
    }
    public List<String> loadSkills(String sessionId, List<String> skillIds, String callerUserId) {
        requireSessionCaller(sessionId, callerUserId);
        sessionRegistry.requireMutableTools(sessionId);
        return skillManager().loadSkills(getSession(sessionId), skillIds, callerUserId);
    }
    public List<String> loadSubAgents(String sessionId, List<AgentDefinition> definitions, String callerUserId) {
        requireSessionCaller(sessionId, callerUserId);
        sessionRegistry.requireMutableTools(sessionId);
        return subAgentManager().loadSubAgents(getSession(sessionId), definitions, callerUserId);
    }
    void requireSessionCaller(String sessionId, String callerUserId) {
        String ownerUserId = sessionRegistry.requireUserId(sessionId);
        if (callerUserId == null || callerUserId.isBlank() || !callerUserId.equals(ownerUserId)) {
            throw new ForbiddenException("session is unavailable");
        }
    }
    public record SessionCreationResult(String sessionId, List<String> loadedSubAgentIds, List<String> loadedSkillIds, AgentDefinition executableDefinition) { }
    private record AgentBuildResult(Agent agent, InProcessAgentSession[] sessionRef) { }
}

