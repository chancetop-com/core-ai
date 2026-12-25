package ai.core.server.session;

import ai.core.agent.Agent;
import ai.core.agent.AgentPersistence;
import ai.core.server.agent.AgentDefinitionStore;
import ai.core.server.approval.AgentToolApprovalPolicyResolver;
import ai.core.server.approval.ApprovalHostType;
import ai.core.server.approval.ApprovalWaitTimeoutAction;
import ai.core.server.approval.CheckpointResumeState;
import ai.core.server.approval.ToolApprovalCheckpointRecord;
import ai.core.server.approval.ToolApprovalRecord;
import ai.core.server.approval.ToolApprovalService;
import ai.core.server.approval.ToolApprovalStatus;
import ai.core.server.approval.ToolApprovalStore;
import ai.core.server.approval.ToolExecutionState;
import ai.core.server.domain.AgentDefinition;
import ai.core.server.domain.ToolRef;
import ai.core.server.domain.ToolRegistryEntry;
import ai.core.server.tool.ToolRegistryService;
import ai.core.session.InProcessAgentSession;
import ai.core.tool.approval.AgentHarnessSnapshot;
import ai.core.tool.approval.AgentPauseState;
import ai.core.tool.approval.ToolApprovalPauseHandler;
import ai.core.tool.approval.ToolApprovalPolicy;
import ai.core.utils.JsonUtil;
import core.framework.db.Database;

import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Function;

/**
 * Attaches {@link ToolApprovalPolicy} and transactional {@link ToolApprovalPauseHandler}
 * to {@link InProcessAgentSession} instances across creation, dynamic tool loading, and rebuild.
 *
 * @author Stephen
 */
public class SessionApprovalWiring {
    private static List<ToolRef> definitionToolRefs(AgentDefinition definition) {
        if (definition == null) return List.of();
        if (definition.publishedConfig != null && definition.publishedConfig.tools != null) {
            return definition.publishedConfig.tools;
        }
        return definition.tools != null ? definition.tools : List.of();
    }

    private static List<ToolRef> combineRefs(List<ToolRef> base, List<ToolRef> extra) {
        var combined = new ArrayList<ToolRef>();
        if (base != null) combined.addAll(base);
        if (extra != null) combined.addAll(extra);
        return combined;
    }

    private static void populateUsage(ToolApprovalCheckpointRecord cp, Agent agent) {
        var usage = agent.getCurrentTokenUsage();
        cp.tokenInput = usage != null ? (long) usage.getPromptTokens() : 0L;
        cp.tokenOutput = usage != null ? (long) usage.getCompletionTokens() : 0L;
        cp.tokenCached = usage != null && usage.getPromptTokensDetails() != null
                ? (long) usage.getPromptTokensDetails().cachedTokens : 0L;
        cp.costUsd = agent.getCurrentCostUsd();
    }

    private final ToolApprovalService approvalService;
    private final ToolApprovalStore approvalStore;
    private final ToolRegistryService toolRegistryService;
    private final ChatMessageService chatMessageService;
    private final AgentDefinitionStore agentDefinitionStore;
    private final Database database;
    private volatile Function<String, String> activeA2ATaskIdResolver;

    public SessionApprovalWiring(ToolApprovalService approvalService, ToolApprovalStore approvalStore,
                                 ToolRegistryService toolRegistryService, ChatMessageService chatMessageService,
                                 AgentDefinitionStore agentDefinitionStore, Database database) {
        this.approvalService = approvalService;
        this.approvalStore = approvalStore;
        this.toolRegistryService = toolRegistryService;
        this.chatMessageService = chatMessageService;
        this.agentDefinitionStore = agentDefinitionStore;
        this.database = database;
    }

    public void setActiveA2ATaskIdResolver(Function<String, String> activeA2ATaskIdResolver) {
        this.activeA2ATaskIdResolver = activeA2ATaskIdResolver;
    }

    public void attachForAdHocSession(InProcessAgentSession session, String sessionId, String userId) {
        if (session == null) return;
        session.setToolApprovalPauseHandler(createPauseHandler(sessionId, userId, null));
    }

    public void attachForAgentSession(InProcessAgentSession session, AgentDefinition definition, String sessionId, String userId) {
        if (session == null) return;
        attachPolicy(session.agent(), definitionToolRefs(definition));
        session.setToolApprovalPauseHandler(createPauseHandler(sessionId, userId, definition != null ? definition.id : null));
    }

    public void attachOnRebuild(InProcessAgentSession session, String sessionId, String userId, String agentId,
                                List<ToolRef> baseRefs, List<ToolRef> dynamicRefs) {
        if (session == null) return;
        attachPolicy(session.agent(), combineRefs(baseRefs, dynamicRefs));
        session.setToolApprovalPauseHandler(createPauseHandler(sessionId, userId, agentId));
    }

    public void refreshPolicyAfterDynamicLoad(InProcessAgentSession session, String sessionId, List<ToolRef> addedRefs) {
        if (session == null) return;
        var allDynamic = new ArrayList<ToolRef>();
        List<ToolRef> baseRefs = loadExistingMetaRefs(sessionId, allDynamic);
        if (addedRefs != null) allDynamic.addAll(addedRefs);
        attachPolicy(session.agent(), combineRefs(baseRefs, allDynamic));
    }

    private List<ToolRef> loadExistingMetaRefs(String sessionId, List<ToolRef> allDynamic) {
        if (chatMessageService == null) return List.of();
        var meta = chatMessageService.getSessionMeta(sessionId);
        if (meta == null) return List.of();
        if (meta.loadedTools != null) allDynamic.addAll(meta.loadedTools);
        if (meta.agentId == null || agentDefinitionStore == null) return List.of();
        return agentDefinitionStore.get(meta.agentId)
                .map(SessionApprovalWiring::definitionToolRefs).orElse(List.of());
    }

    public void attachPolicy(Agent agent, List<ToolRef> toolRefs) {
        if (agent == null || agent.getExecutionContext() == null) return;
        var entries = toolRegistryService != null ? toolRegistryService.listTools(null) : List.<ToolRegistryEntry>of();
        ToolApprovalPolicy policy = AgentToolApprovalPolicyResolver.resolve(toolRefs, entries);
        agent.getExecutionContext().setToolApprovalPolicy(policy);
    }

    public ToolApprovalPauseHandler createPauseHandler(String sessionId, String userId, String agentId) {
        return (agent, pauseState, harnessSnapshot) -> persistPause(sessionId, userId, agentId, agent, pauseState, harnessSnapshot);
    }

    private ToolApprovalPauseHandler.ApprovalPauseAck persistPause(String sessionId, String userId, String agentId,
                                                                   Agent agent, AgentPauseState pauseState,
                                                                   AgentHarnessSnapshot snapshot) {
        var now = approvalService != null ? approvalService.now() : ZonedDateTime.now();
        var approvalId = "apr_" + UUID.randomUUID();
        var a2aTaskId = activeA2ATaskIdResolver != null ? activeA2ATaskIdResolver.apply(sessionId) : null;
        var identity = new PauseIdentity(sessionId, userId, agentId, a2aTaskId, approvalId, now);
        var approval = buildApprovalRecord(identity, pauseState);
        if (approvalService != null) {
            var previousVersion = approvalStore != null
                    ? approvalStore.findCheckpoint(ApprovalHostType.SESSION, sessionId)
                    .map(cp -> cp.checkpointVersion != null ? cp.checkpointVersion : 0).orElse(0)
                    : 0;
            var checkpoint = buildCheckpointRecord(identity, previousVersion + 1, agent, pauseState, snapshot);
            if (database != null) {
                try (var tx = database.beginTransaction()) {
                    approvalService.parkInCurrentTransaction(approval, checkpoint);
                    tx.commit();
                }
            } else {
                approvalService.parkInCurrentTransaction(approval, checkpoint);
            }
        }
        var pageUrl = approvalService != null
                ? approvalService.approvalPageUrl(approvalId)
                : "/approvals/" + approvalId;
        return new ToolApprovalPauseHandler.ApprovalPauseAck(approvalId, pageUrl,
                approval.waitExpiresAt != null ? approval.waitExpiresAt.toString() : null);
    }

    private ToolApprovalRecord buildApprovalRecord(PauseIdentity id, AgentPauseState pauseState) {
        var pending = pauseState.getPendingApproval();
        var approval = new ToolApprovalRecord();
        approval.approvalId = id.approvalId();
        approval.hostType = ApprovalHostType.SESSION;
        approval.hostId = id.sessionId();
        approval.sessionId = id.sessionId();
        approval.a2aTaskId = id.a2aTaskId();
        approval.agentId = id.agentId() != null ? id.agentId() : "session";
        approval.initiatorUserId = id.userId();
        approval.expectedApproverId = id.userId();
        approval.callId = pending.callId();
        approval.toolName = pending.toolName();
        approval.toolSourceType = pending.toolSourceType();
        approval.toolNamespace = pending.toolNamespace();
        approval.toolDisplaySource = pending.toolDisplaySource();
        approval.matchedRefId = pending.matchedRefId();
        approval.canonicalArgsJson = pending.canonicalArgsJson();
        approval.argsSha256 = pending.argsSha256();
        approval.status = ToolApprovalStatus.PENDING;
        approval.executionState = ToolExecutionState.NOT_STARTED;
        approval.businessGuideUrl = pending.businessGuideUrl();
        approval.waitExpiresAt = pending.waitTimeoutSeconds() != null ? id.now().plusSeconds(pending.waitTimeoutSeconds()) : null;
        approval.onWaitTimeout = ApprovalWaitTimeoutAction.parseOrDefault(pending.onWaitTimeout());
        approval.createdAt = id.now();
        approval.updatedAt = id.now();
        return approval;
    }

    private ToolApprovalCheckpointRecord buildCheckpointRecord(PauseIdentity id, int checkpointVersion, Agent agent,
                                                               AgentPauseState pauseState, AgentHarnessSnapshot snapshot) {
        var cp = new ToolApprovalCheckpointRecord();
        cp.hostType = ApprovalHostType.SESSION;
        cp.hostId = id.sessionId();
        cp.sessionId = id.sessionId();
        cp.a2aTaskId = id.a2aTaskId();
        cp.sessionTurnId = pauseState.getSessionTurnId();
        cp.sessionCommandMode = pauseState.getSessionCommandMode();
        cp.approvalId = id.approvalId();
        cp.checkpointVersion = checkpointVersion;
        cp.originalInput = snapshot != null && snapshot.originalQuery() != null ? snapshot.originalQuery() : "";
        cp.agentPersistenceJson = new AgentPersistence().serialization(agent);
        cp.harnessStateJson = snapshot != null ? JsonUtil.toJson(snapshot) : "{}";
        cp.definitionSnapshotJson = "{}";
        cp.pendingCallJson = JsonUtil.toJson(pauseState.getPendingCall());
        cp.remainingCallsJson = JsonUtil.toJson(pauseState.getRemainingCalls());
        cp.runtimeVariablesJson = "{}";
        cp.turnsUsed = snapshot != null ? snapshot.turnsUsed() : 0;
        cp.activeElapsedMs = snapshot != null ? snapshot.activeElapsedMs() : 0L;
        cp.pausedAt = id.now();
        populateUsage(cp, agent);
        cp.resumeState = CheckpointResumeState.WAITING;
        cp.resumeEpoch = 0L;
        cp.resumeAttempts = 0;
        cp.createdAt = id.now();
        cp.updatedAt = id.now();
        return cp;
    }

    private record PauseIdentity(String sessionId, String userId, String agentId, String a2aTaskId,
                                 String approvalId, ZonedDateTime now) {
    }
}
