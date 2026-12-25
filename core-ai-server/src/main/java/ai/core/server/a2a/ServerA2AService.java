package ai.core.server.a2a;

import ai.core.a2a.A2AInvocationResult;
import ai.core.a2a.A2ATaskState;
import ai.core.api.a2a.AgentCard;
import ai.core.api.a2a.CancelTaskRequest;
import ai.core.api.a2a.GetTaskRequest;
import ai.core.api.a2a.Message;
import ai.core.api.a2a.SendMessageRequest;
import ai.core.api.a2a.StreamResponse;
import ai.core.api.a2a.Task;
import ai.core.api.a2a.TaskState;
import ai.core.api.server.session.ApprovalDecision;
import ai.core.server.agent.AgentCallAccessPolicy;
import ai.core.server.agent.AgentDefinitionService;
import ai.core.server.agent.PersonalAssistantService;
import ai.core.server.approval.ToolApprovalService;
import ai.core.server.messaging.RpcClient;
import ai.core.server.messaging.SessionOwnershipRegistry;
import ai.core.server.session.AgentSessionManager;
import ai.core.server.session.ChatMessageService;
import ai.core.session.InProcessAgentSession;
import core.framework.inject.Inject;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import core.framework.web.exception.BadRequestException;
import core.framework.web.exception.NotFoundException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * Server-side A2A provider backed by core-ai-server agent sessions.
 *
 * @author xander
 */
public class ServerA2AService {
    private static final Logger LOGGER = LoggerFactory.getLogger(ServerA2AService.class);
    private static final long TERMINAL_TASK_TTL_MILLIS = TimeUnit.MINUTES.toMillis(30);

    private static boolean isValidDecision(String decision) {
        return "approve".equalsIgnoreCase(decision) || "deny".equalsIgnoreCase(decision);
    }

    private static String extractDecision(Message msg) {
        var text = msg.extractText().trim().toLowerCase(Locale.ROOT);
        if ("approve".equals(text) || "allow".equals(text)) return "approve";
        if ("deny".equals(text) || "reject".equals(text)) return "deny";
        if (msg.parts == null) return null;
        for (var part : msg.parts) {
            if (!(part.data instanceof Map<?, ?> data)) continue;
            var decision = data.get("decision");
            if (decision != null) return String.valueOf(decision);
        }
        return null;
    }

    private static String extractCallId(Message msg) {
        if (msg.parts == null) return null;
        for (var part : msg.parts) {
            if (!(part.data instanceof Map<?, ?> data)) continue;
            var callId = data.get("call_id");
            if (callId != null) return String.valueOf(callId);
            callId = data.get("callId");
            if (callId != null) return String.valueOf(callId);
        }
        return null;
    }

    private static String taskId(GetTaskRequest request) {
        if (request == null || request.id == null || request.id.isBlank()) {
            throw new BadRequestException("taskId required");
        }
        return request.id;
    }

    private static String taskId(CancelTaskRequest request) {
        if (request == null || request.id == null || request.id.isBlank()) {
            throw new BadRequestException("taskId required");
        }
        return request.id;
    }

    @Inject
    AgentDefinitionService agentDefinitionService;
    @Inject
    AgentSessionManager sessionManager;
    @Inject
    ChatMessageService chatMessageService;
    @Inject
    AgentCallAccessPolicy accessPolicy;
    @Inject
    PersonalAssistantService personalAssistantService;

    @Inject
    A2ATaskRegistry taskRegistry;
    @Inject
    SessionOwnershipRegistry ownershipRegistry;
    @Inject
    RpcClient rpcClient;
    @Inject
    A2AEventRelay eventRelay;
    @Inject
    A2AMessageAttachments messageAttachments;
    private final ConcurrentMap<String, A2ATaskState> tasks = new ConcurrentHashMap<>();
    private final ConcurrentMap<String, String> activeTaskBySession = new ConcurrentHashMap<>();
    private volatile ToolApprovalService toolApprovalService;

    public void setToolApprovalService(ToolApprovalService toolApprovalService) {
        this.toolApprovalService = toolApprovalService;
    }

    private ServerA2AApprovalBridge approvalBridge() {
        return new ServerA2AApprovalBridge(this, toolApprovalService);
    }

    public String activeTaskIdForSession(String sessionId) {
        if (sessionId == null) return null;
        var taskId = activeTaskBySession.get(sessionId);
        if (taskId == null) return null;
        var state = tasks.get(taskId);
        if (state == null || state.isTerminal()) {
            activeTaskBySession.remove(sessionId, taskId);
            return null;
        }
        return taskId;
    }

    A2ARemoteTaskGateway remote() {
        return new A2ARemoteTaskGateway(this);
    }

    A2ATaskState localTask(String taskId) {
        return tasks.get(taskId);
    }

    void checkCanRun(String userId, String agentId) {
        accessPolicy.checkCanRun(userId, agentId);
    }

    public AgentCard agentCard(String agentId) {
        return ServerA2AAgentCardFactory.from(agentDefinitionService.getEntity(agentId));
    }

    public A2AInvocationResult send(String rawAgentId, SendMessageRequest request, String userId) {
        pruneTerminalTasks();
        validateMessageRequest(request);
        var agentId = personalAssistantService.resolve(rawAgentId, userId);
        accessPolicy.checkCanRun(userId, agentId);
        if (request.message.taskId != null && !request.message.taskId.isBlank()) {
            return A2AInvocationResult.ofTask(resumeTask(request.message, userId));
        }
        if (contextOwnedByAnotherPod(request.message.contextId)) {
            var returnImmediately = request.configuration != null && Boolean.TRUE.equals(request.configuration.returnImmediately);
            return A2AInvocationResult.ofTask(startTaskRemotely(agentId, request, userId, !returnImmediately));
        }
        if (request.configuration != null && Boolean.TRUE.equals(request.configuration.returnImmediately)) {
            var state = createTask(agentId, request, userId, ServerA2ATaskOptions.empty());
            return A2AInvocationResult.ofTask(state.toTask());
        }
        return A2AInvocationResult.ofTask(createSyncTask(agentId, request, userId));
    }

    public A2ATaskState stream(String rawAgentId, SendMessageRequest request, String userId,
                               Consumer<StreamResponse> streamSender, Runnable closeStream) {
        pruneTerminalTasks();
        validateMessageRequest(request);
        var agentId = personalAssistantService.resolve(rawAgentId, userId);
        accessPolicy.checkCanRun(userId, agentId);
        if (request.message.taskId != null && !request.message.taskId.isBlank()) {
            return resumeTask(request.message, userId, streamSender, closeStream);
        }
        if (contextOwnedByAnotherPod(request.message.contextId)) {
            return streamTaskRemotely(agentId, request, userId, streamSender, closeStream);
        }
        return createTask(agentId, request, userId, ServerA2ATaskOptions.stream(streamSender, closeStream));
    }

    public Task getTask(GetTaskRequest request) {
        pruneTerminalTasks();
        var id = taskId(request);
        var task = tasks.get(id);
        if (task != null) {
            return task.toTask();
        }
        var snapshot = remote().get(id);
        if (snapshot == null) {
            throw new NotFoundException("task not found");
        }
        return snapshot.toTask();
    }

    public Task cancelTask(CancelTaskRequest request) {
        pruneTerminalTasks();
        var id = taskId(request);
        var task = tasks.get(id);
        if (task != null) {
            if (task.isTerminal()) return task.toTask();
            return cancelLocalTask(task);
        }
        var snapshot = remote().get(id);
        if (snapshot == null) throw new NotFoundException("task not found");
        if (snapshot.isTerminal()) return snapshot.toTask();
        return remote().cancel(snapshot);
    }

    private Task createSyncTask(String agentId, SendMessageRequest request, String userId) {
        return createSyncTask(null, agentId, request, userId);
    }

    private Task createSyncTask(String taskId, String agentId, SendMessageRequest request, String userId) {
        var future = new CompletableFuture<Task>();
        var options = ServerA2ATaskOptions.sync(taskId, future);
        var state = createTask(agentId, request, userId, options);
        try {
            return future.get(options.effectiveWaitTimeout().toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            cancelAndFail(state, e);
            return state.toTask();
        } catch (TimeoutException e) {
            cancelAndFail(state, e);
            return state.toTask();
        } catch (Exception e) {
            fail(state, e);
            return state.toTask();
        }
    }

    A2ATaskState createTask(String agentId, SendMessageRequest request, String userId,
                            ServerA2ATaskOptions options) {
        var session = session(request.message.contextId, agentId, userId, options.effectiveSource());
        var resolvedTaskId = options.taskId != null && !options.taskId.isBlank() ? options.taskId : UUID.randomUUID().toString();
        var state = new A2ATaskState(resolvedTaskId, session.id(), session);
        state.setState(TaskState.WORKING);
        tasks.put(resolvedTaskId, state);
        activeTaskBySession.put(session.id(), resolvedTaskId);
        saveTask(state);

        var adapter = new ServerA2AEventAdapter(state, options, taskRegistry, eventRelay, sessionManager);
        state.attachEventListener(adapter);
        state.setStreamCloser(() -> {
            adapter.stopStreaming();
            if (options.closeStream != null) options.closeStream.run();
        });
        if (options.streamSender != null) {
            options.streamSender.accept(StreamResponse.ofTask(state.toTask()));
        }

        var userText = request.extractUserText();
        LOGGER.info("creating server A2A task, agentId={}, taskId={}, contextId={}", agentId, resolvedTaskId, session.id());
        var delivered = messageAttachments.deliver(session.id(), userId, request.message, userText);
        var inputId = UUID.randomUUID().toString();
        recordUserTurn(session.id(), delivered.text(), inputId);
        var disposition = session.sendTrackedMessage(delivered.text(), null, delivered.contents(), inputId);
        if (disposition == InProcessAgentSession.SendDisposition.REJECTED) {
            chatMessageService.discardUserInputSeq(session.id(), inputId);
        }
        return state;
    }

    private void recordUserTurn(String sessionId, String userText, String inputId) {
        if (userText == null || userText.isBlank()) return;
        chatMessageService.writeUserMessageForInput(sessionId, userText, inputId);
    }

    private InProcessAgentSession session(String contextId, String agentId, String userId, String source) {
        if (contextId != null && !contextId.isBlank()) {
            return sessionManager.getSessionForAgentCaller(contextId, agentId, userId);
        }
        var definition = agentDefinitionService.getEntity(agentId);
        var result = sessionManager.createSessionFromAgent(definition, null, userId, source);
        return sessionManager.getSession(result.sessionId());
    }

    private Task resumeTask(Message message, String userId) {
        var state = tasks.get(message.taskId);
        if (state != null) {
            sessionManager.requireSessionOwner(state.contextId, userId);
            return resumeLocalTask(state, message, null, null, userId).toTask();
        }
        return remote().resume(remote().require(message.taskId), message, userId);
    }

    private A2ATaskState resumeTask(Message message, String userId,
                                    Consumer<StreamResponse> streamSender, Runnable closeStream) {
        var state = tasks.get(message.taskId);
        if (state != null) {
            sessionManager.requireSessionOwner(state.contextId, userId);
            return resumeLocalTask(state, message, streamSender, closeStream, userId);
        }
        var snapshot = snapshot(message.taskId);
        return streamResumeRemotely(snapshot, message, userId, streamSender, closeStream);
    }

    @SuppressFBWarnings("CFS_CONFUSING_FUNCTION_SEMANTICS")
    A2ATaskState resumeLocalTask(A2ATaskState state, Message message,
                                         Consumer<StreamResponse> streamSender, Runnable closeStream) {
        return resumeLocalTask(state, message, streamSender, closeStream, null);
    }

    @SuppressFBWarnings("CFS_CONFUSING_FUNCTION_SEMANTICS")
    A2ATaskState resumeLocalTask(A2ATaskState state, Message message,
                                         Consumer<StreamResponse> streamSender, Runnable closeStream, String userId) {
        if (state == null) {
            throw new NotFoundException("task not found");
        }
        if (state.getState() != TaskState.INPUT_REQUIRED) {
            throw new BadRequestException("task is not awaiting input");
        }
        var decision = extractDecision(message);
        if (!isValidDecision(decision)) {
            throw new BadRequestException("decision must be approve or deny");
        }
        var callId = extractCallId(message);
        var resolvedCallId = callId != null ? callId : state.getAwaitCallId();
        if (resolvedCallId == null) {
            throw new BadRequestException("callId required");
        }
        boolean approve = !"deny".equalsIgnoreCase(decision);
        if (approvalBridge().tryDecidePendingApproval(state, resolvedCallId, approve, userId)) {
            state.setState(TaskState.WORKING);
            state.clearAwait();
            saveTask(state);
            if (streamSender != null) {
                state.resumeStream(streamSender, closeStream);
                streamSender.accept(StreamResponse.ofTask(state.toTask()));
            }
            return state;
        }
        var approvalDecision = approve ? ApprovalDecision.APPROVE : ApprovalDecision.DENY;
        state.setState(TaskState.WORKING);
        state.clearAwait();
        saveTask(state);
        if (streamSender != null) {
            state.resumeStream(streamSender, closeStream);
            streamSender.accept(StreamResponse.ofTask(state.toTask()));
        }
        state.session.approveToolCall(resolvedCallId, approvalDecision);
        return state;
    }

    public void prepareTaskForApprovalResume(String taskId, InProcessAgentSession session) {
        approvalBridge().prepareTaskForApprovalResume(taskId, session, tasks, activeTaskBySession);
    }

    public void failTaskForApproval(String taskId, String errorMessage) {
        approvalBridge().failTaskForApproval(taskId, errorMessage, tasks, activeTaskBySession);
    }

    public Task startTaskOnOwner(A2AStartTaskCommandPayload payload, String userId) {
        if (payload == null || payload.request == null) throw new BadRequestException("request required");
        validateMessageRequest(payload.request);
        if (Boolean.TRUE.equals(payload.synchronous)) {
            return createSyncTask(payload.taskId, payload.agentId, payload.request, userId);
        }
        return createTask(payload.agentId, payload.request, userId, ServerA2ATaskOptions.taskId(payload.taskId)).toTask();
    }

    public Task cancelTaskOnOwner(String taskId) {
        var state = tasks.get(taskId);
        if (state == null) throw new NotFoundException("task not found");
        return cancelLocalTask(state);
    }

    public Task resumeTaskOnOwner(Message message, String userId) {
        var state = tasks.get(message.taskId);
        if (state == null) throw new NotFoundException("task not found");
        sessionManager.requireSessionOwner(state.contextId, userId);
        return resumeLocalTask(state, message, null, null, userId).toTask();
    }

    private Task cancelLocalTask(A2ATaskState task) {
        if (task.isTerminal()) return task.toTask();
        approvalBridge().cancelPendingSessionApproval(task.contextId);
        task.session.cancelTurn();
        task.setState(TaskState.CANCELED);
        task.clearAwait();
        task.detachEventListener();
        activeTaskBySession.remove(task.contextId, task.taskId);
        saveTask(task);
        return task.toTask();
    }

    private Task startTaskRemotely(String agentId, SendMessageRequest request, String userId, boolean synchronous) {
        return remote().start(agentId, request, userId, synchronous);
    }

    private A2ATaskState streamTaskRemotely(String agentId, SendMessageRequest request, String userId,
                                            Consumer<StreamResponse> streamSender, Runnable closeStream) {
        return remote().streamStart(agentId, request, userId, streamSender, closeStream);
    }

    private A2ATaskState streamResumeRemotely(A2ATaskSnapshot snapshot, Message message, String userId,
                                              Consumer<StreamResponse> streamSender, Runnable closeStream) {
        return remote().streamResume(snapshot, message, userId, streamSender, closeStream);
    }

    A2ATaskSnapshot snapshot(String taskId) {
        return remote().require(taskId);
    }

    private boolean contextOwnedByAnotherPod(String contextId) {
        return remote().ownedByAnotherPod(contextId);
    }

    void saveTask(A2ATaskState state) {
        if (sessionManager != null) {
            sessionManager.touchSession(state.contextId);
        }
        if (taskRegistry != null) {
            taskRegistry.save(state);
        }
    }

    void validateMessageRequest(SendMessageRequest request) {
        if (request == null || request.message == null || request.message.parts == null || request.message.parts.isEmpty()) {
            throw new BadRequestException("message.parts required");
        }
    }

    void cancelAndFail(A2ATaskState state, Exception e) {
        state.session.cancelTurn();
        fail(state, e);
    }

    void fail(A2ATaskState state, Exception e) {
        state.setState(TaskState.FAILED);
        state.errorMessage = e.getMessage();
        state.clearAwait();
        state.detachEventListener();
        saveTask(state);
    }

    void pruneTerminalTasks() {
        var cutoff = System.currentTimeMillis() - TERMINAL_TASK_TTL_MILLIS;
        tasks.entrySet().removeIf(entry -> entry.getValue().isTerminal()
                && entry.getValue().updatedAtMillis() < cutoff);
    }
}
