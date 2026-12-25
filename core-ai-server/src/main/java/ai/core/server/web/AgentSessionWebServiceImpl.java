package ai.core.server.web;

import ai.core.api.server.AgentSessionWebService;
import ai.core.api.server.agent.GenerateAgentDraftResponse;
import ai.core.api.server.session.ApproveToolCallRequest;
import ai.core.api.server.session.CreateSessionRequest;
import ai.core.api.server.session.CreateSessionResponse;
import ai.core.api.server.session.DatasetConfigEntry;
import ai.core.api.server.session.ForkSessionRequest;
import ai.core.api.server.session.ForkSessionResponse;
import ai.core.api.server.session.IdName;
import ai.core.api.server.session.LoadSkillsRequest;
import ai.core.api.server.session.LoadSkillsResponse;
import ai.core.api.server.session.LoadSubAgentsRequest;
import ai.core.api.server.session.LoadSubAgentsResponse;
import ai.core.api.server.session.LoadToolsRequest;
import ai.core.api.server.session.LoadToolsResponse;
import ai.core.api.server.session.SendMessageRequest;
import ai.core.api.server.session.SessionConfig;
import ai.core.api.server.session.SessionHistoryResponse;
import ai.core.api.server.session.SessionInfo;
import ai.core.api.server.session.SessionStatus;
import ai.core.api.server.session.SessionStatusResponse;
import ai.core.api.server.session.UnloadSkillsRequest;
import ai.core.api.server.session.UnloadSkillsResponse;
import ai.core.api.server.tool.ToolRefView;
import ai.core.server.agent.AgentDraftGenerator;
import ai.core.server.agent.AgentDefinitionService;
import ai.core.server.agent.AgentNameResolutionService;
import ai.core.server.agent.PersonalAssistantService;
import ai.core.server.apiuser.ApiUserQuotaService;
import ai.core.server.apiuser.PermissionService;
import ai.core.server.rbac.PermissionCodes;
import ai.core.server.rbac.PermissionsRequired;
import ai.core.server.web.auth.AuthContext;
import ai.core.server.domain.ChatSession;
import ai.core.server.domain.ToolRef;
import ai.core.server.messaging.CommandPublisher;
import ai.core.server.messaging.PgCommandQueue;
import ai.core.server.messaging.RpcClient;
import ai.core.server.messaging.SessionCommand;
import ai.core.server.messaging.SessionOwnershipRegistry;
import ai.core.server.messaging.TurnStateRegistry;
import ai.core.server.messaging.TurnStatusResolver;
import ai.core.server.session.AgentSessionManager;
import ai.core.server.session.ChatMessageService;
import ai.core.server.session.SessionKnowledgeHelper;
import ai.core.server.session.SessionState;
import ai.core.server.session.fork.SessionForkService;
import ai.core.server.skill.SkillSdkAssignmentPlanService;
import ai.core.server.skill.SkillService;
import ai.core.server.tool.LoadedToolRefNames;
import ai.core.server.tool.ToolRefMapper;
import ai.core.server.tool.ToolRegistryService;
import ai.core.server.util.IdLists;
import ai.core.server.web.sse.SessionChannelService;
import ai.core.utils.JsonUtil;
import core.framework.inject.Inject;
import core.framework.web.exception.ConflictException;
import core.framework.log.ActionLogContext;
import core.framework.web.Session;
import core.framework.web.WebContext;
import core.framework.web.exception.BadRequestException;
import core.framework.web.exception.ForbiddenException;
import core.framework.web.exception.NotFoundException;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * @author stephen
 */
@PermissionsRequired(PermissionCodes.CHAT_USE)
public class AgentSessionWebServiceImpl implements AgentSessionWebService {
    private static final String SESSION_STATE_KEY = "agent-session-state";

    private static ToolRefView toToolRefView(ToolRef ref) {
        return ToolRefMapper.toView(ref);
    }

    private static List<ToolRef> toToolRefs(List<ToolRefView> views) {
        if (views == null) return null;
        return views.stream().map(ToolRefMapper::toDomain).toList();
    }

    private static List<IdName> toIdNames(List<String> ids, List<String> names) {
        var result = new ArrayList<IdName>(ids.size());
        for (int i = 0; i < ids.size() && i < names.size(); i++) {
            var v = new IdName();
            v.id = ids.get(i);
            v.name = names.get(i);
            result.add(v);
        }
        return result;
    }

    @Inject WebContext webContext;
    @Inject AgentSessionManager sessionManager;
    @Inject AgentDefinitionService agentDefinitionService;
    @Inject AgentNameResolutionService agentNameResolutionService;
    @Inject AgentDraftGenerator agentDraftGenerator;
    @Inject ToolRegistryService toolRegistryService;
    @Inject SkillService skillService;
    @Inject SkillSdkAssignmentPlanService sdkAssignmentPlanService;
    @Inject ChatMessageService chatMessageService;
    @Inject SessionChannelService sessionChannelService;
    @Inject CommandPublisher commandPublisher;
    @Inject PgCommandQueue pgCommandQueue;
    @Inject SessionForkService sessionForkService;
    @Inject SessionOwnershipRegistry ownershipRegistry;
    @Inject TurnStateRegistry turnStateRegistry;
    @Inject RpcClient rpcClient;
    @Inject SessionCreateHelper createHelper;
    @Inject PermissionService permissionService;
    @Inject ApiUserQuotaService apiUserQuotaService;
    @Inject PersonalAssistantService personalAssistantService;
    private volatile SessionWebApprovalBridge approvalBridge;

    public void setApprovalBridge(SessionWebApprovalBridge approvalBridge) {
        this.approvalBridge = approvalBridge;
    }

    @Override
    public CreateSessionResponse create(CreateSessionRequest request) {
        var userId = AuthContext.userId(webContext);
        ActionLogContext.put("user_id", userId);
        var keyId = AuthContext.keyId(webContext);
        var agentId = personalAssistantService.resolve(resolveAgentId(request, userId), userId);

        if (agentId != null && !agentId.isBlank()) {
            ActionLogContext.put("agent_id", agentId);
            permissionService.check(userId, PermissionService.RESOURCE_TYPE_AGENT, agentId);
        }
        apiUserQuotaService.checkQuota(userId);

        String sessionId = null;
        var state = new SessionState();
        state.userId = userId;
        state.config = request.config != null ? request.config : new SessionConfig();
        if (request.datasetConfigs != null && !request.datasetConfigs.isEmpty()) state.config.datasetConfigs = request.datasetConfigs;
        SessionKnowledgeHelper.validateConfig(userId, state.config);
        var loadedSubAgents = new ArrayList<IdName>();
        var loadedSkills = new ArrayList<IdName>();

        try {
            if (agentId != null && !agentId.isBlank()) {
                sessionId = createHelper.createSessionFromAgent(agentId, state, userId, loadedSubAgents, loadedSkills, keyId);
            } else {
                sessionId = sessionManager.createSession(request.config, userId, keyId != null ? "api" : "chat", keyId);
                state.fromAgent = false;
            }
            state.sessionId = sessionId;

            var loadedTools = createHelper.loadToolsOnSessionCreate(sessionId, request, userId);
            var extraLoadedSkills = createHelper.loadSkillsOnSessionCreate(sessionId, request, userId);
            if (extraLoadedSkills != null) {
                for (var skill : extraLoadedSkills) {
                    if (loadedSkills.stream().noneMatch(s -> s.id.equals(skill.id))) loadedSkills.add(skill);
                }
            }
            createHelper.loadExtraSubAgentsOnSessionCreate(sessionId, request, loadedSubAgents, userId);

            createHelper.saveSessionState(sessionId, state);

            var response = new CreateSessionResponse();
            response.sessionId = sessionId;
            response.loadedTools = loadedTools;
            response.loadedSkills = loadedSkills.isEmpty() ? null : loadedSkills;
            response.loadedSubAgents = loadedSubAgents.isEmpty() ? null : loadedSubAgents;
            return response;
        } catch (RuntimeException | Error e) {
            if (sessionId != null) sessionManager.abortSessionCreation(sessionId);
            throw e;
        }
    }

    private String resolveAgentId(CreateSessionRequest request, String userId) {
        if (request.agentName == null) return request.agentId;
        if (request.agentId != null && !request.agentId.isBlank()) {
            throw new BadRequestException("specify either agent_id or agent_name, not both", "INVALID_AGENT_REFERENCE");
        }
        ActionLogContext.put("requested_agent_name", request.agentName.trim());
        return agentNameResolutionService.resolve(request.agentName, userId);
    }

    @Override
    public ForkSessionResponse fork(String sessionId, ForkSessionRequest request) {
        var userId = AuthContext.userId(webContext);
        var keyId = AuthContext.keyId(webContext);
        ActionLogContext.put("user_id", userId);
        ActionLogContext.put("session_id", sessionId);
        var idempotencyKey = webContext.request().header("Idempotency-Key").orElse(null);
        var defaultSource = keyId != null ? "api" : "chat";
        return sessionForkService.fork(new SessionForkService.ForkCommand(
                sessionId, userId, keyId, defaultSource, idempotencyKey, request, keyId == null));
    }

    @Override
    public void sendMessage(String sessionId, SendMessageRequest request) {
        var userId = AuthContext.userId(webContext);
        ActionLogContext.put("user_id", userId);
        ActionLogContext.put("session_id", sessionId);
        apiUserQuotaService.checkQuota(userId);
        if (approvalBridge != null) approvalBridge.requireNotWaitingApproval(sessionId);
        if (chatMessageService != null) SessionKnowledgeHelper.requireSessionNotSealed(userId, chatMessageService.getSessionMeta(sessionId));
        var pendingFiles = AttachmentMessageHelper.collectPendingFiles(sessionId, request);
        var multimodalAttachments = AttachmentMessageHelper.collectMultimodalAttachments(request);
        var message = AttachmentMessageHelper.buildMessageWithAttachments(request);
        var command = SessionCommand.sendMessage(sessionId, userId, message,
                request.variables != null ? new HashMap<>(request.variables) : null,
                pendingFiles, multimodalAttachments);
        commandPublisher.publish(command);
    }

    @Override
    public void approve(String sessionId, ApproveToolCallRequest request) {
        var userId = AuthContext.userId(webContext);
        ActionLogContext.put("user_id", userId);
        ActionLogContext.put("session_id", sessionId);
        if (chatMessageService != null) SessionKnowledgeHelper.requireSessionNotSealed(userId, chatMessageService.getSessionMeta(sessionId));
        if (approvalBridge != null && approvalBridge.tryDecide(sessionId, request, webContext)) return;
        var command = SessionCommand.approveToolCall(sessionId, userId, request.callId, request.decision);
        commandPublisher.publish(command);
    }

    @Override
    public SessionInfo getInfo(String sessionId) {
        var userId = AuthContext.userId(webContext);
        ActionLogContext.put("user_id", userId);
        ActionLogContext.put("session_id", sessionId);
        var meta = readableSessionMeta(sessionId, userId, true);
        var response = new SessionInfo();
        response.id = sessionId;
        response.agentId = meta.agentId;
        response.workspaceId = meta.workspaceId;
        if (meta.loadedTools != null && !meta.loadedTools.isEmpty()) {
            response.loadedTools = meta.loadedTools.stream()
                    .filter(ref -> ref != null && ref.id != null && !ref.id.isBlank())
                    .map(AgentSessionWebServiceImpl::toToolRefView)
                    .toList();
        }
        response.loadedSkillIds = IdLists.clean(meta.loadedSkillIds);
        response.loadedSubAgentIds = IdLists.clean(meta.loadedSubAgentIds);
        if (meta.datasetConfig != null && !meta.datasetConfig.isEmpty()) {
            response.datasetConfig = meta.datasetConfig.stream().map(config -> {
                var entry = new DatasetConfigEntry();
                entry.datasetId = config.datasetId;
                entry.permission = config.permission != null ? config.permission.name() : null;
                entry.isOutput = config.isOutput;
                return entry;
            }).toList();
        }
        response.knowledgeConfig = SessionKnowledgeHelper.toViews(meta.knowledgeConfig);
        response.forkedFromSessionId = meta.forkedFromSessionId;
        response.forkedFromMessageSeq = meta.forkedFromMessageSeq;
        response.detachedNoTools = Boolean.TRUE.equals(meta.detachedNoTools);
        if (approvalBridge != null) response.pendingApproval = approvalBridge.pendingView(sessionId);
        return response;
    }

    @Override
    public SessionHistoryResponse history(String sessionId) {
        var userId = AuthContext.userId(webContext);
        ActionLogContext.put("user_id", userId);
        ActionLogContext.put("session_id", sessionId);
        readableSessionMeta(sessionId, userId, false);
        return SessionHistoryHelper.build(chatMessageService, sessionId);
    }

    @Override
    public SessionStatusResponse status(String sessionId) {
        var userId = AuthContext.userId(webContext);
        ActionLogContext.put("user_id", userId);
        ActionLogContext.put("session_id", sessionId);
        var meta = readableSessionMeta(sessionId, userId, false);
        var response = new SessionStatusResponse();
        response.sessionId = sessionId;
        // The Redis turn registry is the cross-pod source of truth for turn liveness;
        // the pod-local channel view only refines the answer (error nuance, Redis-down fallback).
        response.status = approvalBridge != null && approvalBridge.isWaitingApproval(sessionId)
                ? SessionStatus.WAITING_APPROVAL
                : TurnStatusResolver.resolve(turnStateRegistry.liveness(sessionId), sessionChannelService.status(sessionId));
        if (meta != null) {
            response.createdAt = meta.createdAt != null ? meta.createdAt.toInstant() : null;
            response.lastActiveAt = meta.lastMessageAt != null ? meta.lastMessageAt.toInstant() : null;
            response.messageCount = meta.messageCount != null ? (int) Math.min(meta.messageCount, (long) Integer.MAX_VALUE) : null;
        }
        return response;
    }

    private ChatSession readableSessionMeta(String sessionId, String userId, boolean required) {
        var meta = chatMessageService.getSessionMeta(sessionId);
        if (meta == null) {
            if (required) throw new NotFoundException("session not found, sessionId=" + sessionId);
            return null;
        }
        if (meta.deletedAt != null || AuthContext.keyId(webContext) == null && ChatSession.isInternalDerived(meta)) {
            throw new NotFoundException("session not found, sessionId=" + sessionId);
        }
        if (meta.userId != null && !meta.userId.equals(userId)) {
            throw new ForbiddenException("session does not belong to current user");
        }
        return meta;
    }

    @Override
    public void cancel(String sessionId) {
        var userId = AuthContext.userId(webContext);
        readableSessionMeta(sessionId, userId, true);
        ActionLogContext.put("user_id", userId);
        ActionLogContext.put("session_id", sessionId);
        if (pgCommandQueue != null) pgCommandQueue.cancelPendingForSession(sessionId, userId);
        var command = SessionCommand.cancelTurn(sessionId, userId);
        commandPublisher.publish(command);
    }

    @Override
    public GenerateAgentDraftResponse generateAgentDraft(String sessionId) {
        var userId = AuthContext.userId(webContext);
        ActionLogContext.put("user_id", userId);
        ActionLogContext.put("session_id", sessionId);

        if (isLocalOwner(sessionId)) {
            var session = sessionManager.getSession(sessionId, resolveSessionState(sessionId), userId);
            return agentDraftGenerator.generate(session);
        } else {
            var command = SessionCommand.generateAgentDraft(sessionId, userId, rpcClient.newRequestId());
            return rpcClient.call(command, GenerateAgentDraftResponse.class);
        }
    }

    @Override
    public LoadToolsResponse loadTools(String sessionId, LoadToolsRequest request) {
        var userId = AuthContext.userId(webContext);
        ActionLogContext.put("user_id", userId);
        ActionLogContext.put("session_id", sessionId);
        requireNotComparisonSession(sessionId);

        if (isLocalOwner(sessionId)) {
            List<IdName> loadedTools = loadToolsForLocalOwner(sessionId, request, userId);
            var response = new LoadToolsResponse();
            response.loadedTools = loadedTools;
            return response;
        } else {
            var toolRefs = toToolRefs(request.tools);
            var payload = JsonUtil.toJson(Map.of("tools", toolRefs != null ? toolRefs : List.of()));
            var command = SessionCommand.loadTools(sessionId, userId, payload, rpcClient.newRequestId());
            return rpcClient.call(command, LoadToolsResponse.class, PodLocalExecutor.LONG_TIMEOUT);
        }
    }

    private List<IdName> loadToolsForLocalOwner(String sessionId, LoadToolsRequest request, String callerUserId) {
        if (request.tools == null || request.tools.isEmpty()) return List.of();
        var loadedRefs = sessionManager.loadToolRefs(sessionId, toToolRefs(request.tools), callerUserId);
        return LoadedToolRefNames.toIdNames(loadedRefs, toolRegistryService);
    }

    @Override
    public LoadSkillsResponse loadSkills(String sessionId, LoadSkillsRequest request) {
        var userId = AuthContext.userId(webContext);
        ActionLogContext.put("user_id", userId);
        ActionLogContext.put("session_id", sessionId);
        requireNotComparisonSession(sessionId);

        var cleanSkillIds = IdLists.clean(request.skillIds);
        if (request.sdkPlanDigest != null && !request.sdkPlanDigest.isBlank()) {
            var plan = sdkAssignmentPlanService.plan(cleanSkillIds);
            if (!request.sdkPlanDigest.equals(plan.planDigest)) {
                throw new ConflictException("skill capability plan changed; refresh and retry");
            }
        }
        if (isLocalOwner(sessionId)) {
            var response = new LoadSkillsResponse();
            response.loadedSkills = toIdNames(cleanSkillIds, sessionManager.loadSkills(sessionId, cleanSkillIds, userId));
            return response;
        } else {
            var payload = JsonUtil.toJson(Map.of("skillIds", cleanSkillIds));
            var command = SessionCommand.loadSkills(sessionId, userId, payload, rpcClient.newRequestId());
            return rpcClient.call(command, LoadSkillsResponse.class);
        }
    }

    @Override
    public UnloadSkillsResponse unloadSkills(String sessionId, UnloadSkillsRequest request) {
        var userId = AuthContext.userId(webContext);
        ActionLogContext.put("user_id", userId);
        ActionLogContext.put("session_id", sessionId);
        requireNotComparisonSession(sessionId);

        var cleanSkillIds = IdLists.clean(request.skillIds);
        if (isLocalOwner(sessionId)) {
            var response = new UnloadSkillsResponse();
            response.remainingSkills = sessionManager.unloadSkills(sessionId, cleanSkillIds, userId);
            return response;
        } else {
            var payload = JsonUtil.toJson(Map.of("skillIds", cleanSkillIds));
            var command = SessionCommand.unloadSkills(sessionId, userId, payload, rpcClient.newRequestId());
            return rpcClient.call(command, UnloadSkillsResponse.class);
        }
    }

    @Override
    public LoadSubAgentsResponse loadSubAgents(String sessionId, LoadSubAgentsRequest request) {
        var userId = AuthContext.userId(webContext);
        ActionLogContext.put("user_id", userId);
        ActionLogContext.put("session_id", sessionId);
        requireNotComparisonSession(sessionId);

        var cleanAgentIds = IdLists.clean(request.agentIds);
        if (isLocalOwner(sessionId)) {
            var definitions = cleanAgentIds.stream().map(agentDefinitionService::getEntity).toList();
            var ids = definitions.stream().map(d -> d.id).toList();
            var response = new LoadSubAgentsResponse();
            response.loadedSubAgents = toIdNames(ids, sessionManager.loadSubAgents(sessionId, definitions, userId));
            return response;
        } else {
            var payload = JsonUtil.toJson(Map.of("agentIds", cleanAgentIds));
            var command = SessionCommand.loadSubAgents(sessionId, userId, payload, rpcClient.newRequestId());
            return rpcClient.call(command, LoadSubAgentsResponse.class);
        }
    }
    @Override
    public void close(String sessionId) {
        var userId = AuthContext.userId(webContext);
        ActionLogContext.put("user_id", userId);
        ActionLogContext.put("session_id", sessionId);
        var command = SessionCommand.closeSession(sessionId, userId);
        commandPublisher.publish(command);
    }
    private void requireNotComparisonSession(String sessionId) {
        var meta = chatMessageService.getSessionMeta(sessionId);
        if (meta != null && meta.comparisonId != null) {
            throw new BadRequestException("comparison sessions do not support runtime tool or skill loading");
        }
        if (ChatSession.isDetachedNoTools(meta)) {
            throw new BadRequestException("detached chat sessions do not support runtime tool, skill, or sub-agent loading");
        }
    }
    private SessionState resolveSessionState(String sessionId) {
        Session httpSession = webContext.request().session();
        if (httpSession == null) return null;
        return SessionState.fromJson(httpSession.get(SESSION_STATE_KEY + ":" + sessionId).orElse(null));
    }
    private boolean isLocalOwner(String sessionId) {
        return ownershipRegistry == null || ownershipRegistry.isOwner(sessionId);
    }
}
