package ai.core.server.a2a;

import ai.core.agent.AttachedContent;
import ai.core.api.a2a.Part;
import ai.core.api.a2a.CancelTaskRequest;
import ai.core.api.a2a.GetTaskRequest;
import ai.core.api.a2a.SendMessageRequest;
import ai.core.api.a2a.SendMessageConfiguration;
import ai.core.api.a2a.StreamResponse;
import ai.core.api.a2a.Task;
import ai.core.api.a2a.TaskState;
import ai.core.api.server.session.AgentEventListener;
import ai.core.api.server.session.ApprovalDecision;
import ai.core.api.server.session.TextChunkEvent;
import ai.core.api.server.session.ToolApprovalRequestEvent;
import ai.core.api.server.session.TurnCompleteEvent;
import ai.core.server.agent.AgentCallAccessPolicy;
import ai.core.server.agent.AgentDefinitionService;
import ai.core.server.agent.PersonalAssistantStubs;
import ai.core.server.domain.AgentDefinition;
import ai.core.server.domain.AgentPublishedConfig;
import ai.core.server.domain.ToolRef;
import ai.core.server.domain.ToolSourceType;
import ai.core.server.messaging.CommandType;
import ai.core.server.messaging.RpcClient;
import ai.core.server.messaging.SessionCommand;
import ai.core.server.messaging.SessionOwnershipRegistry;
import ai.core.server.session.AgentSessionManager;
import ai.core.server.session.ChatMessageService;
import ai.core.session.InProcessAgentSession;
import ai.core.utils.JsonUtil;
import core.framework.web.Request;
import core.framework.web.exception.ForbiddenException;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.Mockito.argThat;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ServerA2AServiceTest {
    @Test
    void agentCardUsesPublishedServerToolsAsSkills() {
        var service = service();
        service.agentDefinitionService = new FakeAgentDefinitionService(definition());

        var card = service.agentCard("agent-1");

        assertEquals("reviewer", card.name);
        assertEquals("review code", card.description);
        assertEquals("agent-1", card.supportedInterfaces.getFirst().tenant);
        assertEquals("/api/a2a", card.supportedInterfaces.getFirst().url);
        assertTrue(card.capabilities.streaming);
        assertEquals(List.of("text/plain", "application/json"), card.defaultInputModes);
        assertEquals("reviewer", card.skills.getFirst().name);
        assertTrue(card.skills.stream().anyMatch(skill -> "jira-search".equals(skill.id)));
        assertTrue(card.skills.stream().anyMatch(skill -> "github-mcp".equals(skill.id)));
    }

    @Test
    void resolverUsesTenantForUnifiedA2AEndpoint() {
        var request = mock(Request.class);
        when(request.queryParams()).thenReturn(Map.of());
        var messageRequest = request("hello");
        messageRequest.tenant = "agent-1";

        assertEquals("agent-1", A2AAgentIdResolver.resolve(request, messageRequest));
    }

    @Test
    void newTaskIsRecordedAsAUserTurnInTheChatHistory() {
        var service = service();
        service.agentDefinitionService = new FakeAgentDefinitionService(definition());
        mockSession(service);

        service.stream("agent-1", request("review the diff"), "user-1", event -> { }, () -> { });

        verify(service.chatMessageService).writeUserMessageForInput(eq("context-1"), eq("review the diff"), any());
    }

    @Test
    void filePartsAreDeliveredToTheSessionLikeAChatMessage() {
        var service = service();
        service.agentDefinitionService = new FakeAgentDefinitionService(definition());
        var mockSession = mockSession(service);
        var contents = List.of(AttachedContent.ofUrl("https://host/a.png", AttachedContent.AttachedContentType.IMAGE));
        var deliveredText = "review the diff\n\nhttps://host/a.png";
        service.messageAttachments = mock(A2AMessageAttachments.class);
        when(service.messageAttachments.deliver(eq("context-1"), eq("user-1"), any(), eq("review the diff")))
                .thenReturn(new A2AMessageAttachments.Delivered(deliveredText, contents));
        var request = request("review the diff");
        request.message.parts = List.of(Part.text("review the diff"), Part.file("a.png", "image/png", "https://host/a.png"));

        service.stream("agent-1", request, "user-1", event -> { }, () -> { });

        verify(mockSession.session()).sendTrackedMessage(eq(deliveredText), isNull(), same(contents), any());
        verify(service.chatMessageService).writeUserMessageForInput(eq("context-1"), eq(deliveredText), any());
    }

    @Test
    void taskWithoutTextRecordsNoUserTurn() {
        var service = service();
        service.agentDefinitionService = new FakeAgentDefinitionService(definition());
        mockSession(service);
        var request = new SendMessageRequest();
        request.message = new ai.core.api.a2a.Message();
        request.message.parts = List.of(Part.data(Map.of("decision", "approve")));

        service.stream("agent-1", request, "user-1", event -> { }, () -> { });

        verify(service.chatMessageService, never()).writeUserMessageForInput(any(), any(), any());
    }

    @Test
    void streamingResumeReusesExistingTaskAndRebindsStream() {
        var service = service();
        service.agentDefinitionService = new FakeAgentDefinitionService(definition());
        var session = mockSession(service);

        var firstEvents = new ArrayList<StreamResponse>();
        var firstClosed = new AtomicBoolean(false);
        var state = service.stream("agent-1", request("hello"), "user-1", firstEvents::add, () -> firstClosed.set(true));
        fire(session.listeners, listener -> listener.onToolApprovalRequest(
                ToolApprovalRequestEvent.of("context-1", "call-1", "shell", "{}", null)));

        assertEquals(TaskState.INPUT_REQUIRED, state.getState());
        assertTrue(firstClosed.get());

        var secondEvents = new ArrayList<StreamResponse>();
        var resumeRequest = request("approve");
        resumeRequest.message.taskId = state.taskId;
        resumeRequest.message.parts = List.of(Part.data(Map.of("decision", "approve")));

        var resumed = service.stream("agent-1", resumeRequest, "user-1", secondEvents::add, () -> {
        });

        assertSame(state, resumed);
        verify(session.session).approveToolCall("call-1", ApprovalDecision.APPROVE);
        // an approval resumes the turn; it is not a second user turn in the conversation
        verify(service.chatMessageService, times(1)).writeUserMessageForInput(eq("context-1"), eq("hello"), any());

        fire(session.listeners, listener -> listener.onTextChunk(TextChunkEvent.of("context-1", "done")));
        fire(session.listeners, listener -> listener.onTurnComplete(TurnCompleteEvent.of("context-1", "done")));

        assertTrue(secondEvents.stream().anyMatch(event -> event.artifactUpdate != null));
        assertEquals(TaskState.COMPLETED, state.getState());
    }

    @Test
    void cancelCompletedLocalTaskKeepsTerminalState() {
        var service = service();
        service.agentDefinitionService = new FakeAgentDefinitionService(definition());
        var session = mockSession(service);
        var state = service.stream("agent-1", request("hello"), "user-1", event -> {
        }, () -> {
        });
        fire(session.listeners, listener -> listener.onTextChunk(TextChunkEvent.of("context-1", "done")));
        fire(session.listeners, listener -> listener.onTurnComplete(TurnCompleteEvent.of("context-1", "done")));
        var request = new CancelTaskRequest();
        request.id = state.taskId;

        var task = service.cancelTask(request);

        assertEquals(TaskState.COMPLETED, task.status.state);
        assertEquals(TaskState.COMPLETED, state.getState());
        verify(session.session, never()).cancelTurn();
    }

    @Test
    void getTaskFallsBackToSharedSnapshot() {
        var service = service();
        var registry = new FakeTaskRegistry();
        registry.snapshots.put("task-1", snapshot("task-1", "context-1", "pod-a", TaskState.COMPLETED, "done"));
        service.taskRegistry = registry;
        var request = new GetTaskRequest();
        request.id = "task-1";

        var task = service.getTask(request);

        assertEquals("task-1", task.id);
        assertEquals("context-1", task.contextId);
        assertEquals(TaskState.COMPLETED, task.status.state);
        assertEquals("done", task.artifacts.getFirst().parts.getFirst().text);
    }

    @Test
    void cancelTaskForwardsToOwnerPodWhenTaskIsNotLocal() {
        var service = service();
        var registry = new FakeTaskRegistry();
        registry.snapshots.put("task-1", snapshot("task-1", "context-1", "owner-pod", TaskState.WORKING, null));
        var rpcClient = mock(RpcClient.class);
        when(rpcClient.newRequestId()).thenReturn("req-1");
        var canceled = new Task();
        canceled.id = "task-1";
        canceled.status = ai.core.api.a2a.TaskStatus.of(TaskState.CANCELED);
        when(rpcClient.callToPod(eq("owner-pod"), any(SessionCommand.class), same(Task.class), any(Duration.class)))
                .thenReturn(canceled);
        service.taskRegistry = registry;
        service.rpcClient = rpcClient;
        var request = new CancelTaskRequest();
        request.id = "task-1";

        var task = service.cancelTask(request);

        assertEquals(TaskState.CANCELED, task.status.state);
        verify(rpcClient).callToPod(eq("owner-pod"), argThat(command ->
                        command.type() == CommandType.A2A_CANCEL_TASK
                                && "context-1".equals(command.sessionId())
                                && "req-1".equals(command.requestId())
                                && command.payload().contains("task-1")),
                same(Task.class), any(Duration.class));
    }

    @Test
    void sendWithRemoteContextStartsTaskOnOwnerPod() {
        var service = service();
        var registry = new FakeTaskRegistry();
        var ownership = mock(SessionOwnershipRegistry.class);
        when(ownership.getOwner("context-1")).thenReturn("owner-pod");
        when(ownership.getHostname()).thenReturn("gateway-pod");
        var rpcClient = mock(RpcClient.class);
        when(rpcClient.newRequestId()).thenReturn("req-1");
        var remoteTask = new Task();
        remoteTask.id = "remote-task";
        remoteTask.contextId = "context-1";
        remoteTask.status = ai.core.api.a2a.TaskStatus.of(TaskState.WORKING);
        when(rpcClient.callToPod(eq("owner-pod"), any(SessionCommand.class), same(Task.class), any(Duration.class)))
                .thenReturn(remoteTask);
        service.taskRegistry = registry;
        service.ownershipRegistry = ownership;
        service.rpcClient = rpcClient;
        var request = request("hello");
        request.message.contextId = "context-1";
        var config = new SendMessageConfiguration();
        config.returnImmediately = Boolean.TRUE;
        request.configuration = config;

        var result = service.send("agent-1", request, "user-1");

        assertEquals("remote-task", result.task.id);
        verify(rpcClient).callToPod(eq("owner-pod"), argThat(command -> {
            if (command.type() != CommandType.A2A_START_TASK || !"context-1".equals(command.sessionId())) return false;
            var payload = JsonUtil.fromJson(A2AStartTaskCommandPayload.class, command.payload());
            return "agent-1".equals(payload.agentId)
                    && "context-1".equals(payload.request.message.contextId)
                    && Boolean.FALSE.equals(payload.synchronous);
        }), same(Task.class), any(Duration.class));
    }

    @Test
    void suppliedContextRequiresMatchingSessionCallerAndAgent() {
        var service = service();
        var manager = mock(AgentSessionManager.class);
        when(manager.getSessionForAgentCaller("victim-context", "agent-1", "attacker"))
                .thenThrow(new ForbiddenException("session is unavailable"));
        service.sessionManager = manager;
        var request = request("hello");
        request.message.contextId = "victim-context";

        assertThrows(ForbiddenException.class,
                () -> service.stream("agent-1", request, "attacker", event -> { }, () -> { }));

        verify(manager, never()).getSession("victim-context");
    }

    @Test
    void taskResumeRequiresMatchingSessionCaller() {
        var service = service();
        service.agentDefinitionService = new FakeAgentDefinitionService(definition());
        var session = mockSession(service);
        var state = service.stream("agent-1", request("hello"), "user-1", event -> { }, () -> { });
        fire(session.listeners, listener -> listener.onToolApprovalRequest(
                ToolApprovalRequestEvent.of("context-1", "call-1", "shell", "{}", null)));
        doThrow(new ForbiddenException("session is unavailable"))
                .when(service.sessionManager).requireSessionOwner("context-1", "attacker");
        var resume = request("approve");
        resume.message.taskId = state.taskId;
        resume.message.parts = List.of(Part.data(Map.of("decision", "approve")));

        assertThrows(ForbiddenException.class,
                () -> service.stream("agent-1", resume, "attacker", event -> { }, () -> { }));

        verify(session.session, never()).approveToolCall("call-1", ApprovalDecision.APPROVE);
    }

    @Test
    void remoteTaskResumeDefersCallerAuthorizationToOwnerPod() {
        var service = service();
        var registry = new FakeTaskRegistry();
        registry.snapshots.put("task-1", snapshot(
                "task-1", "context-1", "owner-pod", TaskState.INPUT_REQUIRED, null));
        var manager = mock(AgentSessionManager.class);
        doThrow(new ForbiddenException("session is unavailable"))
                .when(manager).requireSessionOwner("context-1", "user-1");
        var rpcClient = mock(RpcClient.class);
        when(rpcClient.newRequestId()).thenReturn("req-1");
        var remoteTask = new Task();
        remoteTask.id = "task-1";
        remoteTask.contextId = "context-1";
        remoteTask.status = ai.core.api.a2a.TaskStatus.of(TaskState.WORKING);
        when(rpcClient.callToPod(eq("owner-pod"), any(SessionCommand.class), same(Task.class), any(Duration.class)))
                .thenReturn(remoteTask);
        service.sessionManager = manager;
        service.taskRegistry = registry;
        service.rpcClient = rpcClient;
        var request = request("approve");
        request.message.taskId = "task-1";

        var result = service.send("agent-1", request, "user-1");

        assertSame(remoteTask, result.task);
        verify(rpcClient).callToPod(eq("owner-pod"), argThat(command ->
                        command.type() == CommandType.A2A_RESUME_TASK
                                && "user-1".equals(command.userId())),
                same(Task.class), any(Duration.class));
    }

    private ServerA2AService service() {
        var service = new ServerA2AService();
        service.accessPolicy = mock(AgentCallAccessPolicy.class);
        service.chatMessageService = mock(ChatMessageService.class);
        service.personalAssistantService = PersonalAssistantStubs.passThrough();
        service.messageAttachments = new A2AMessageAttachments();
        return service;
    }

    private SendMessageRequest request(String text) {
        var request = new SendMessageRequest();
        request.message = ai.core.api.a2a.Message.user(text);
        return request;
    }

    private MockSession mockSession(ServerA2AService service) {
        var manager = mock(AgentSessionManager.class);
        var session = mock(InProcessAgentSession.class);
        var listeners = new ArrayList<AgentEventListener>();
        when(session.id()).thenReturn("context-1");
        doAnswer(invocation -> {
            listeners.add(invocation.getArgument(0));
            return null;
        }).when(session).onEvent(any());
        doAnswer(invocation -> {
            listeners.remove(invocation.getArgument(0));
            return null;
        }).when(session).removeEvent(any());
        when(manager.createSessionFromAgent(any(AgentDefinition.class), isNull(), eq("user-1"), eq("a2a")))
                .thenReturn(new AgentSessionManager.SessionCreationResult(
                    "context-1", List.of(), List.of(), definition()));
        when(manager.getSession("context-1")).thenReturn(session);
        service.sessionManager = manager;
        return new MockSession(session, listeners);
    }

    private void fire(List<AgentEventListener> listeners, Consumer<AgentEventListener> event) {
        for (var listener : List.copyOf(listeners)) {
            event.accept(listener);
        }
    }

    private AgentDefinition definition() {
        var definition = new AgentDefinition();
        definition.id = "agent-1";
        definition.name = "reviewer";
        definition.description = "review code";
        definition.publishedAt = ZonedDateTime.parse("2026-05-06T00:00:00Z");
        var published = new AgentPublishedConfig();
        published.tools = List.of(
                ToolRef.of("jira-search", ToolSourceType.API),
                ToolRef.of("github-mcp", ToolSourceType.MCP, "github")
        );
        definition.publishedConfig = published;
        return definition;
    }

    private A2ATaskSnapshot snapshot(String taskId, String contextId, String ownerPod, TaskState state, String output) {
        var snapshot = new A2ATaskSnapshot();
        snapshot.taskId = taskId;
        snapshot.contextId = contextId;
        snapshot.ownerPod = ownerPod;
        snapshot.state = state;
        snapshot.output = output;
        snapshot.updatedAtMillis = System.currentTimeMillis();
        return snapshot;
    }

    private static final class FakeAgentDefinitionService extends AgentDefinitionService {
        private final AgentDefinition definition;

        FakeAgentDefinitionService(AgentDefinition definition) {
            this.definition = definition;
        }

        @Override
        public AgentDefinition getEntity(String id) {
            assertEquals(definition.id, id);
            return definition;
        }
    }

    private record MockSession(InProcessAgentSession session, List<AgentEventListener> listeners) {
    }

    private static final class FakeTaskRegistry extends A2ATaskRegistry {
        final Map<String, A2ATaskSnapshot> snapshots = new HashMap<>();

        @Override
        public void save(ai.core.a2a.A2ATaskState state) {
            snapshots.put(state.taskId, A2ATaskSnapshot.from(state, "owner-pod"));
        }

        @Override
        public void save(A2ATaskSnapshot snapshot) {
            snapshots.put(snapshot.taskId, snapshot);
        }

        @Override
        public A2ATaskSnapshot get(String taskId) {
            return snapshots.get(taskId);
        }
    }
}
