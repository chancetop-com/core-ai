package ai.core.server.messaging;

import ai.core.event.EventDeliveryStore;
import ai.core.api.a2a.Message;
import ai.core.api.server.session.ApprovalDecision;
import ai.core.api.server.session.IdName;
import ai.core.api.server.session.SessionStatus;
import ai.core.api.server.session.sse.SseErrorEvent;
import ai.core.api.server.session.sse.SseStatusChangeEvent;
import ai.core.server.a2a.ServerA2AService;
import ai.core.server.agent.AgentDefinitionService;
import ai.core.server.agent.AgentDraftGenerator;
import ai.core.server.sandbox.PendingFile;
import ai.core.server.sandbox.SandboxService;
import ai.core.server.sandboxhub.SandboxHubCommands;
import ai.core.server.session.AgentSessionManager;
import ai.core.server.runtime.CapacityExceededException;
import ai.core.server.session.ChatMessageService;
import ai.core.server.session.SessionKnowledgeHelper;
import ai.core.server.tool.LoadedToolRefNames;
import ai.core.server.tool.ToolRegistryService;
import ai.core.server.util.IdLists;
import ai.core.session.InProcessAgentSession;
import ai.core.utils.JsonUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;

/**
 * @author stephen
 */
public class InProcessCommandHandler {
    private static final Logger LOGGER = LoggerFactory.getLogger(InProcessCommandHandler.class);

    private final AgentSessionManager sessionManager;
    private final ChatMessageService chatMessageService;
    private final SessionOwnershipRegistry ownershipRegistry;
    private final AgentDraftGenerator agentDraftGenerator;
    private final AgentDefinitionService agentDefinitionService;
    private final ServerA2AService serverA2AService;
    private final SandboxService sandboxService;
    private final EventPublisher eventPublisher;
    private final ToolRegistryService toolRegistryService;
    private final ChatMessageAttachments attachments;
    private final ai.core.server.asynctask.AsyncToolTaskService asyncToolTaskService;
    private final SandboxHubCommands sandboxHubCommands;
    private final ai.core.server.session.SessionNoticePrompt sessionNoticePrompt;
    private final AgentEventCommandHandler agentEventCommandHandler;
    private volatile Function<String, Boolean> asyncInvocationCancelHandler;
    private volatile Function<String, Boolean> agentRunCancelHandler;
    private volatile SessionCommandApprovalHelper approvalHelper;

    public InProcessCommandHandler(SessionCommandDependencies sessionDependencies, CommandRpcDependencies rpcDependencies) {
        this.sessionManager = sessionDependencies.sessionManager();
        this.chatMessageService = sessionDependencies.chatMessageService();
        this.ownershipRegistry = sessionDependencies.ownershipRegistry();
        this.agentDraftGenerator = rpcDependencies.agentDraftGenerator();
        this.agentDefinitionService = rpcDependencies.agentDefinitionService();
        this.serverA2AService = rpcDependencies.serverA2AService();
        this.sandboxService = sessionDependencies.sandboxService();
        this.eventPublisher = sessionDependencies.eventPublisher();
        this.sessionNoticePrompt = sessionDependencies.sessionNoticePrompt();
        this.attachments = new ChatMessageAttachments(sessionDependencies.sandboxService(),
                sessionDependencies.objectStorageResolver(), sessionDependencies.attachmentRepository());
        this.toolRegistryService = rpcDependencies.toolRegistryService();
        this.asyncToolTaskService = sessionDependencies.asyncToolTaskService();
        this.sandboxHubCommands = new SandboxHubCommands(rpcDependencies.sandboxHubService());
        this.agentEventCommandHandler = new AgentEventCommandHandler(this.sessionManager, this.chatMessageService, this.ownershipRegistry);
    }

    public void setAsyncInvocationCancelHandler(Function<String, Boolean> handler) {
        this.asyncInvocationCancelHandler = handler;
    }

    public void setAgentRunCancelHandler(Function<String, Boolean> handler) {
        this.agentRunCancelHandler = handler;
    }

    public void setEventDeliveryStore(EventDeliveryStore eventDeliveryStore) {
        this.agentEventCommandHandler.setEventDeliveryStore(eventDeliveryStore);
    }

    public void setSessionApprovalHelper(SessionCommandApprovalHelper approvalHelper) {
        this.approvalHelper = approvalHelper;
    }

    /**
     * Process a single command. Called by {@link CommandConsumer} from any thread.
     */
    public void handle(SessionCommand command) {
        handle(command, null);
    }

    private void handle(SessionCommand command, RpcResponder responder) {
        LOGGER.info("processing command: type={}, sessionId={}", command.type(), command.sessionId());
        if (command.type() == CommandType.AGENT_EVENT_TRIGGER) {
            if (command.sessionId() != null) sessionManager.touchActivity(command.sessionId());
            agentEventCommandHandler.handle(command);
            return;
        }
        try {
            if (command.type() == CommandType.SEND_MESSAGE && command.requestId() != null) eventPublisher.beginMessage(command.sessionId(), command.requestId());
            if (shouldTouchActivity(command)) sessionManager.touchActivity(command.sessionId());
            dispatchCommand(command, responder);
        } catch (Throwable t) {
            handleCommandError(command, t, responder);
        }
    }

    private boolean shouldTouchActivity(SessionCommand command) {
        return command.sessionId() != null && command.type() != CommandType.CLOSE_SESSION
                && command.type() != CommandType.CANCEL_INVOCATION && command.type() != CommandType.CANCEL_AGENT_RUN;
    }

    private void dispatchCommand(SessionCommand command, RpcResponder responder) {
        switch (command.type()) {
            case SEND_MESSAGE -> handleSendMessage(command);
            case TASK_NOTIFICATION -> handleTaskNotification(command);
            case APPROVE_TOOL -> handleApproveTool(command);
            case RESUME_APPROVAL -> handleResumeApproval(command);
            case CANCEL_TURN -> handleCancelTurn(command);
            case CLOSE_SESSION -> handleCloseSession(command);
            case LOAD_TOOLS -> handleLoadTools(command, responder);
            case LOAD_SKILLS -> handleLoadSkills(command, responder);
            case UNLOAD_SKILLS -> handleUnloadSkills(command, responder);
            case LOAD_SUB_AGENTS -> handleLoadSubAgents(command, responder);
            case GENERATE_AGENT_DRAFT -> handleGenerateAgentDraft(command, responder);
            case A2A_START_TASK -> handleA2AStartTask(command, responder);
            case A2A_CANCEL_TASK -> handleA2ACancelTask(command, responder);
            case A2A_RESUME_TASK -> handleA2AResumeTask(command, responder);
            case SANDBOX_CATALOG -> respondOk(responder, command, sandboxHubCommands.catalog(command));
            case SANDBOX_TOOL_CALL -> respondOk(responder, command, sandboxHubCommands.call(command));
            case SANDBOX_TOOL_POLL -> respondOk(responder, command, sandboxHubCommands.poll(command));
            case CANCEL_INVOCATION -> handleCancelInvocation(command, responder);
            case CANCEL_AGENT_RUN -> handleCancelAgentRun(command, responder);
            default -> LOGGER.warn("unknown command type: {}", command.type());
        }
    }

    private void handleResumeApproval(SessionCommand command) {
        if (approvalHelper != null) approvalHelper.handleResumeApproval(command);
    }

    public String handleRpc(SessionCommand command) {
        if (!command.type().rpc()) throw new IllegalArgumentException("not an rpc command, type=" + command.type());
        if (command.requestId() == null || command.requestId().isBlank()) throw new IllegalArgumentException("rpc command must have a requestId, type=" + command.type());
        var responder = new RpcResponder();
        handle(command, responder);
        if (responder.response == null) throw new IllegalStateException("rpc command produced no response, type=" + command.type());
        return responder.response;
    }

    private void handleCommandError(SessionCommand command, Throwable t, RpcResponder responder) {
        LOGGER.error("failed to process command, sessionId={}, type={}", command.sessionId(), command.type(), t);
        if (responder == null && command.type() == CommandType.SEND_MESSAGE && t instanceof CapacityExceededException cap) throw cap;
        publishCommandError(command, t);
        if (command.type().rpc()) tryRespondError(command, t.getMessage(), responder);
    }

    private void tryRespondError(SessionCommand command, String message, RpcResponder responder) {
        try {
            respondError(responder, command, message);
        } catch (Throwable ignored) {
            // best-effort: under OOM responding may also fail; do not rethrow
        }
    }

    @SuppressWarnings("unchecked")
    private void handleSendMessage(SessionCommand command) {
        var payload = JsonUtil.fromJson(Map.class, command.payload());
        var message = (String) payload.get("message");
        var variables = (Map<String, Object>) payload.get("variables");
        if (variables == null || variables.isEmpty()) variables = null;

        LOGGER.info("handleSendMessage: looking up session sessionId={}", command.sessionId());
        if (approvalHelper != null) approvalHelper.requireNotWaitingApproval(command.sessionId());
        var session = sessionManager.getSession(command.sessionId(), null, command.userId());
        SessionKnowledgeHelper.requireSessionNotSealed(command.userId(), chatMessageService.getSessionMeta(command.sessionId()));

        // upload pending files carried in command payload (cross-pod safe)
        var pendingFilesRaw = (List<Map<String, Object>>) payload.get("pendingFiles");
        if (pendingFilesRaw != null && !pendingFilesRaw.isEmpty()) {
            var pendingFiles = new ArrayList<PendingFile>();
            for (var f : pendingFilesRaw) {
                pendingFiles.add(new PendingFile(
                        (String) f.get("fileName"),
                        (String) f.get("container"),
                        (String) f.get("blobName"),
                        (String) f.get("contentType")));
            }
            LOGGER.info("handleSendMessage: uploading {} pending files from command payload", pendingFiles.size());
            sandboxService.uploadFiles(command.sessionId(), command.userId(), pendingFiles);
        }

        var attachedContents = attachments.contents(payload, command.sessionId(), command.userId());
        var stagedPaths = attachments.stageInto(command.sessionId(), command.userId(), payload);
        var agentMessage = attachments.appendSandboxPaths(message, stagedPaths);
        agentMessage = attachments.appendVideoDownloadHints(agentMessage, payload);
        var inputId = UUID.randomUUID().toString();
        chatMessageService.writeUserMessageForInput(command.sessionId(), attachments.appendVideoHints(agentMessage, attachedContents), inputId);
        var channelId = (String) payload.get("channelId");
        var noticeRecipient = (String) payload.get("noticeRecipient");
        if (channelId != null && noticeRecipient != null) {
            sessionNoticePrompt.answeredAndRefresh(session, command.userId(), channelId, noticeRecipient);
        }
        LOGGER.info("handleSendMessage: sending message to agent");
        if (session.sendTrackedMessage(agentMessage, variables, attachedContents, inputId) == InProcessAgentSession.SendDisposition.REJECTED) {
            chatMessageService.discardUserInputSeq(command.sessionId(), inputId);
        }
        LOGGER.info("handleSendMessage: message sent to agent");

        // Renew session ownership after a successful command (session is active)
        ownershipRegistry.renew(command.sessionId());
    }

    /**
     * Injects a finished long-running tool call back into its session. The delivery flag is claimed
     * before the injection so a task announced twice — two replicas polling it on the same tick — is
     * only ever injected once, and handed back when the injection fails so the sweep retries it.
     * <p>
     * Failures are swallowed on purpose: the generic command error path pushes an ERROR status down the
     * session's SSE channel, and a transient rebuild failure must not flip a user's chat into an error
     * state over work they never asked about directly.
     */
    @SuppressWarnings("unchecked")
    private void handleTaskNotification(SessionCommand command) {
        var payload = JsonUtil.fromJson(Map.class, command.payload());
        var taskId = (String) payload.get("taskId");
        var status = (String) payload.get("status");
        var notification = (String) payload.get("notification");
        var toolName = (String) payload.get("tool");
        if (!asyncToolTaskService.claimNotificationDelivery(taskId)) {
            LOGGER.info("async task notification already delivered, skipping, taskId={}, sessionId={}", taskId, command.sessionId());
            return;
        }
        try {
            var session = sessionManager.getSession(command.sessionId(), null, command.userId());
            if (chatMessageService != null) SessionKnowledgeHelper.requireSessionNotSealed(command.userId(), chatMessageService.getSessionMeta(command.sessionId()));
            session.notifyTask(taskId, status, toolName, notification);
            ownershipRegistry.renew(command.sessionId());
            LOGGER.info("async task notification injected, taskId={}, sessionId={}, status={}", taskId, command.sessionId(), status);
        } catch (RuntimeException | Error e) {
            asyncToolTaskService.releaseNotificationDelivery(taskId);
            LOGGER.warn("failed to inject async task notification, will retry, taskId={}, sessionId={}", taskId, command.sessionId(), e);
        }
    }

    private void handleApproveTool(SessionCommand command) {
        var payload = JsonUtil.fromJson(Map.class, command.payload());
        var callId = (String) payload.get("callId");
        var decision = ApprovalDecision.valueOf((String) payload.get("decision"));

        var session = sessionManager.getSession(command.sessionId());
        session.approveToolCall(callId, decision);
        ownershipRegistry.renew(command.sessionId());
    }

    private void handleCancelTurn(SessionCommand command) {
        boolean cancelledApproval = approvalHelper != null && approvalHelper.cancelPending(command.sessionId(), "session turn cancelled");
        if (!cancelledApproval || sessionManager.hasLocalSession(command.sessionId())) {
            var session = sessionManager.getSession(command.sessionId());
            session.cancelTurn();
        }
        publishCancelAcknowledged(command.sessionId());
    }

    private void handleCloseSession(SessionCommand command) {
        if (approvalHelper != null) approvalHelper.cancelPending(command.sessionId(), "session closed");
        sessionManager.closeSession(command.sessionId());
    }

    // --- RPC handlers ---

    private void handleLoadTools(SessionCommand command, RpcResponder responder) {
        var payload = JsonUtil.fromJson(SessionCommandPayloads.LoadToolsPayload.class, command.payload());
        var toolRefs = payload != null ? payload.tools() : null;
        if (toolRefs == null || toolRefs.isEmpty()) {
            respondOk(responder, command, JsonUtil.toJson(Map.of("loadedTools", List.of())));
            return;
        }
        var loadedTools = sessionManager.loadToolRefs(command.sessionId(), toolRefs, command.userId());
        var idNames = LoadedToolRefNames.toIdNames(loadedTools, toolRegistryService);
        var result = JsonUtil.toJson(Map.of("loadedTools", idNames));
        respondOk(responder, command, result);
    }

    private void publishCommandError(SessionCommand command, Throwable t) {
        if (command.type().rpc() || command.sessionId() == null || eventPublisher == null) return;
        var message = t.getMessage();
        if (message == null || message.isBlank()) message = t.getClass().getSimpleName();
        try {
            var error = new SseErrorEvent();
            error.message = message;
            error.detail = t.getClass().getName();
            eventPublisher.publish(command.sessionId(), error);

            var status = new SseStatusChangeEvent();
            status.status = SessionStatus.ERROR;
            eventPublisher.publish(command.sessionId(), status);
        } catch (Throwable publishError) {
            LOGGER.warn("failed to publish command error event, sessionId={}", command.sessionId(), publishError);
        }
    }

    private void publishCancelAcknowledged(String sessionId) {
        if (sessionId == null || eventPublisher == null) return;
        try {
            var status = new SseStatusChangeEvent();
            status.status = SessionStatus.IDLE;
            eventPublisher.publish(sessionId, status);
        } catch (Throwable publishError) {
            LOGGER.warn("failed to publish cancel acknowledgement, sessionId={}", sessionId, publishError);
        }
    }

    private void handleLoadSkills(SessionCommand command, RpcResponder responder) {
        var payload = JsonUtil.fromJson(SessionCommandPayloads.LoadSkillsPayload.class, command.payload());
        var skillIds = IdLists.clean(payload != null ? payload.skillIds() : null);
        var names = sessionManager.loadSkills(command.sessionId(), skillIds, command.userId());
        var idNames = new ArrayList<IdName>(skillIds.size());
        for (int i = 0; i < skillIds.size() && i < names.size(); i++) {
            var v = new IdName();
            v.id = skillIds.get(i);
            v.name = names.get(i);
            idNames.add(v);
        }
        var result = JsonUtil.toJson(Map.of("loadedSkills", idNames));
        respondOk(responder, command, result);
    }

    private void handleUnloadSkills(SessionCommand command, RpcResponder responder) {
        var payload = JsonUtil.fromJson(SessionCommandPayloads.UnloadSkillsPayload.class, command.payload());
        var skillIds = IdLists.clean(payload != null ? payload.skillIds() : null);
        if (skillIds.isEmpty()) {
            var remaining = sessionManager.unloadSkills(command.sessionId(), List.of(), command.userId());
            respondOk(responder, command, JsonUtil.toJson(Map.of("remainingSkills", remaining)));
            return;
        }
        var remaining = sessionManager.unloadSkills(command.sessionId(), skillIds, command.userId());
        var result = JsonUtil.toJson(Map.of("remainingSkills", remaining));
        respondOk(responder, command, result);
    }

    private void handleLoadSubAgents(SessionCommand command, RpcResponder responder) {
        var payload = JsonUtil.fromJson(SessionCommandPayloads.LoadSubAgentsPayload.class, command.payload());
        var agentIds = IdLists.clean(payload != null ? payload.agentIds() : null);
        if (agentIds.isEmpty()) {
            respondOk(responder, command, JsonUtil.toJson(Map.of("loadedSubAgents", List.of())));
            return;
        }
        var definitions = agentIds.stream()
                .map(agentDefinitionService::getEntity)
                .toList();
        var names = sessionManager.loadSubAgents(command.sessionId(), definitions, command.userId());
        var idNames = new ArrayList<IdName>(definitions.size());
        for (int i = 0; i < definitions.size() && i < names.size(); i++) {
            var v = new IdName();
            v.id = definitions.get(i).id;
            v.name = names.get(i);
            idNames.add(v);
        }
        var result = JsonUtil.toJson(Map.of("loadedSubAgents", idNames));
        respondOk(responder, command, result);
    }

    private void handleGenerateAgentDraft(SessionCommand command, RpcResponder responder) {
        var session = sessionManager.getSession(command.sessionId());
        var draft = agentDraftGenerator.generate(session);
        var result = JsonUtil.toJson(draft);
        respondOk(responder, command, result);
    }

    private void handleA2AStartTask(SessionCommand command, RpcResponder responder) {
        var payload = JsonUtil.fromJson(ai.core.server.a2a.A2AStartTaskCommandPayload.class, command.payload());
        var task = serverA2AService.startTaskOnOwner(payload, command.userId());
        respondOk(responder, command, JsonUtil.toJson(task));
    }

    private void handleA2ACancelTask(SessionCommand command, RpcResponder responder) {
        var payload = JsonUtil.fromJson(Map.class, command.payload());
        var taskId = (String) payload.get("taskId");
        var task = serverA2AService.cancelTaskOnOwner(taskId);
        respondOk(responder, command, JsonUtil.toJson(task));
    }

    private void handleA2AResumeTask(SessionCommand command, RpcResponder responder) {
        var message = JsonUtil.fromJson(Message.class, command.payload());
        var task = serverA2AService.resumeTaskOnOwner(message, command.userId());
        respondOk(responder, command, JsonUtil.toJson(task));
    }

    private void handleCancelInvocation(SessionCommand command, RpcResponder responder) {
        var payload = JsonUtil.fromJson(Map.class, command.payload());
        var invocationId = (String) payload.get("invocationId");
        var handler = asyncInvocationCancelHandler;
        boolean cancelled = handler != null && Boolean.TRUE.equals(handler.apply(invocationId));
        respondOk(responder, command, JsonUtil.toJson(Map.of("cancelled", cancelled)));
    }

    private void handleCancelAgentRun(SessionCommand command, RpcResponder responder) {
        var payload = JsonUtil.fromJson(Map.class, command.payload());
        var runId = (String) payload.get("runId");
        var handler = agentRunCancelHandler;
        boolean cancelled = handler != null && Boolean.TRUE.equals(handler.apply(runId));
        respondOk(responder, command, JsonUtil.toJson(Map.of("cancelled", cancelled)));
    }

    // --- RPC response helpers ---

    private void respondOk(RpcResponder responder, SessionCommand command, String payloadJson) {
        var requestId = command.requestId();
        if (requestId == null) return;  // not an RPC command, no response needed
        var response = RpcClient.okResponse(payloadJson);
        respond(responder, requestId, response);
    }

    private void respondError(RpcResponder responder, SessionCommand command, String message) {
        var requestId = command.requestId();
        if (requestId == null) return;
        var response = RpcClient.errorResponse(message);
        respond(responder, requestId, response);
    }

    private void respond(RpcResponder responder, String requestId, String response) {
        if (responder != null) {
            responder.response = response;
            return;
        }
        LOGGER.warn("dropping RPC response without a caller, requestId={}", requestId);
    }

    private static final class RpcResponder {
        private String response;
    }
}
