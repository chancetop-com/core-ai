package ai.core.server.messaging;

import ai.core.api.server.session.SessionStatus;
import ai.core.api.a2a.Message;
import ai.core.api.server.session.sse.SseErrorEvent;
import ai.core.api.server.session.sse.SseStatusChangeEvent;
import ai.core.server.blob.ObjectStorageService;
import ai.core.server.blob.ObjectStorageServiceResolver;
import ai.core.server.a2a.ServerA2AService;
import ai.core.server.asynctask.AsyncToolTaskService;
import ai.core.server.runtime.CapacityExceededException;
import ai.core.server.sandbox.PendingFile;
import ai.core.server.sandbox.SandboxService;
import ai.core.server.session.AgentSessionManager;
import ai.core.server.session.ChatMessageService;
import ai.core.server.session.SessionNoticePrompt;
import ai.core.session.InProcessAgentSession;
import ai.core.utils.JsonUtil;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

class InProcessCommandHandlerTest {
    @Test
    void streamingSendPublishesEarlyFailureForItsOwnRequest() {
        var manager = mock(AgentSessionManager.class);
        var events = mock(EventPublisher.class);
        doThrow(new IllegalStateException("session missing")).when(manager).touchActivity("s-1");
        var deps = new SessionCommandDependencies(manager, null, null, null, events, null, null, null, null);
        var handler = new InProcessCommandHandler(deps, new CommandRpcDependencies(null, null, null, null, null));

        handler.handle(SessionCommand.sendMessage("s-1", "u-1", "hello", null).withRequestId("new"));

        var ordered = inOrder(events);
        ordered.verify(events).beginMessage("s-1", "new");
        ordered.verify(events).publish(eq("s-1"), argThat(event ->
                event instanceof SseErrorEvent error && "session missing".equals(error.message)));
        ordered.verify(events).publish(eq("s-1"), argThat(event ->
                event instanceof SseStatusChangeEvent status && status.status == SessionStatus.ERROR));
    }

    @Test
    void publishesSseErrorWhenSendMessageCommandFails() {
        var sessionManager = mock(AgentSessionManager.class);
        var ownershipRegistry = mock(SessionOwnershipRegistry.class);
        var eventPublisher = mock(EventPublisher.class);
        doThrow(new RuntimeException("session missing"))
                .when(sessionManager).getSession("s-1", null, "u-1");
        var sessionDependencies = new SessionCommandDependencies(sessionManager, null, ownershipRegistry, null, eventPublisher, null, null, null, null);
        var rpcDependencies = new CommandRpcDependencies(null, null, null, null, null);
        var handler = new InProcessCommandHandler(sessionDependencies, rpcDependencies);

        handler.handle(SessionCommand.sendMessage("s-1", "u-1", "hello", null));

        verify(eventPublisher).publish(eq("s-1"),
                argThat(event -> event instanceof SseErrorEvent error && "session missing".equals(error.message)));
        verify(eventPublisher).publish(eq("s-1"),
                argThat(event -> event instanceof SseStatusChangeEvent status && status.status == SessionStatus.ERROR));
    }

    @Test
    void channelMessageRefreshesTheNoticeBlockOnTheOwningReplica() {
        var sessionManager = mock(AgentSessionManager.class);
        var chatMessageService = mock(ChatMessageService.class);
        var session = mock(InProcessAgentSession.class);
        when(sessionManager.getSession("s-1", null, "u-1")).thenReturn(session);
        var noticePrompt = mock(SessionNoticePrompt.class);
        var sessionDependencies = new SessionCommandDependencies(sessionManager, chatMessageService,
                mock(SessionOwnershipRegistry.class), null, null, null, null, null, noticePrompt);
        var rpcDependencies = new CommandRpcDependencies(null, null, null, null, null);
        var handler = new InProcessCommandHandler(sessionDependencies, rpcDependencies);

        handler.handle(SessionCommand.channelSendMessage("s-1", "u-1", "publish it", "chan-1", "qqbot:c2c:OPENID"));

        verify(noticePrompt).answeredAndRefresh(session, "u-1", "chan-1", "qqbot:c2c:OPENID");
        // the one writer of the user message, whatever entry point the command came from
        verify(chatMessageService).writeUserMessageForInput(eq("s-1"), eq("publish it"), anyString());
        verify(session).sendTrackedMessage(eq("publish it"), eq(null), eq(null), anyString());
    }

    @Test
    void aNonChannelMessageLeavesTheNoticeBlockAlone() {
        var sessionManager = mock(AgentSessionManager.class);
        var chatMessageService = mock(ChatMessageService.class);
        var session = mock(InProcessAgentSession.class);
        when(sessionManager.getSession("s-1", null, "u-1")).thenReturn(session);
        var noticePrompt = mock(SessionNoticePrompt.class);
        var sessionDependencies = new SessionCommandDependencies(sessionManager, chatMessageService,
                mock(SessionOwnershipRegistry.class), null, null, null, null, null, noticePrompt);
        var rpcDependencies = new CommandRpcDependencies(null, null, null, null, null);
        var handler = new InProcessCommandHandler(sessionDependencies, rpcDependencies);

        handler.handle(SessionCommand.sendMessage("s-1", "u-1", "hello", null));

        verify(noticePrompt, never()).answeredAndRefresh(any(), any(), any(), any());
    }

    @Test
    void downloadsImageAttachmentsBeforeSendingMessage() {
        var sessionManager = mock(AgentSessionManager.class);
        var chatMessageService = mock(ChatMessageService.class);
        var ownershipRegistry = mock(SessionOwnershipRegistry.class);
        var session = mock(InProcessAgentSession.class);
        when(sessionManager.getSession("s-1", null, "u-1")).thenReturn(session);
        var storageService = mock(ObjectStorageService.class);
        when(storageService.downloadObject("uploads", "ai/image.jpg")).thenReturn("image".getBytes(StandardCharsets.UTF_8));
        var storageResolver = mock(ObjectStorageServiceResolver.class);
        when(storageResolver.resolve()).thenReturn(storageService);
        when(storageResolver.multimodalContainer()).thenReturn("uploads");
        var sessionDependencies = new SessionCommandDependencies(sessionManager, chatMessageService, ownershipRegistry,
                null, null, storageResolver, null, null, null);
        var rpcDependencies = new CommandRpcDependencies(null, null, null, null, null);
        var handler = new InProcessCommandHandler(sessionDependencies, rpcDependencies);
        var images = List.of(Map.of(
                "container", "uploads",
                "blobName", "ai/image.jpg",
                "contentType", "image/jpeg",
                "fileName", "image.jpg"));

        handler.handle(SessionCommand.sendMessage("s-1", "u-1", "animate this", null, null, images));

        verify(storageService).downloadObject("uploads", "ai/image.jpg");
        verify(session).sendTrackedMessage(eq("animate this"), eq(null), argThat(contents ->
                contents.size() == 1 && "aW1hZ2U=".equals(contents.getFirst().data)), anyString());
    }

    @Test
    void stagesMultimodalAttachmentsIntoTheSandboxAndTellsTheAgentThePaths() {
        var sessionManager = mock(AgentSessionManager.class);
        var chatMessageService = mock(ChatMessageService.class);
        var ownershipRegistry = mock(SessionOwnershipRegistry.class);
        var sandboxService = mock(SandboxService.class);
        var session = mock(InProcessAgentSession.class);
        when(sessionManager.getSession("s-1", null, "u-1")).thenReturn(session);
        var storageResolver = mock(ObjectStorageServiceResolver.class);
        var storage = mock(ObjectStorageService.class);
        when(storage.downloadObject("uploads", "ai/image.jpg")).thenReturn("image".getBytes(StandardCharsets.UTF_8));
        when(storageResolver.resolve()).thenReturn(storage);
        when(storageResolver.multimodalContainer()).thenReturn("uploads");
        when(sandboxService.stageAttachments(eq("s-1"), eq("u-1"), any()))
                .thenReturn(Map.of("ai/image.jpg", "/workspace/attachments/image.jpg"));
        var sessionDependencies = new SessionCommandDependencies(sessionManager, chatMessageService, ownershipRegistry,
                sandboxService, null, storageResolver, null, null, null);
        var handler = new InProcessCommandHandler(sessionDependencies,
                new CommandRpcDependencies(null, null, null, null, null));
        var images = List.of(Map.of(
                "container", "uploads",
                "blobName", "ai/image.jpg",
                "contentType", "image/jpeg",
                "fileName", "image.jpg"));

        handler.handle(SessionCommand.sendMessage("s-1", "u-1", "animate this", null, null, images));

        verify(session).sendTrackedMessage(argThat(message -> message.contains("Image 1 -> /workspace/attachments/image.jpg")),
                eq(null), any(), anyString());
    }

    @Test
    void rethrowsCapacityExceededOnAsyncSendSoCommandConsumerCanRetry() {
        var sessionManager = mock(AgentSessionManager.class);
        var eventPublisher = mock(EventPublisher.class);
        doThrow(new CapacityExceededException("USER_SESSION_LIMIT", 5, "session limit reached"))
                .when(sessionManager).getSession("s-1", null, "u-1");
        var deps = new SessionCommandDependencies(sessionManager, null, mock(SessionOwnershipRegistry.class),
                null, eventPublisher, null, null, null, null);
        var handler = new InProcessCommandHandler(deps, new CommandRpcDependencies(null, null, null, null, null));

        assertThrows(CapacityExceededException.class,
                () -> handler.handle(SessionCommand.sendMessage("s-1", "u-1", "fork prompt", null)));
        verify(eventPublisher, never()).publish(any(), any());
    }

    @Test
    void passesCallerIdentityWhenUploadingSandboxAttachments() {
        var sessionManager = mock(AgentSessionManager.class);
        var chatMessageService = mock(ChatMessageService.class);
        var ownershipRegistry = mock(SessionOwnershipRegistry.class);
        var sandboxService = mock(SandboxService.class);
        var session = mock(InProcessAgentSession.class);
        when(sessionManager.getSession("s-1", null, "u-1")).thenReturn(session);
        var sessionDependencies = new SessionCommandDependencies(sessionManager, chatMessageService, ownershipRegistry,
                sandboxService, null, null, null, null, null);
        var handler = new InProcessCommandHandler(sessionDependencies,
                new CommandRpcDependencies(null, null, null, null, null));
        var files = List.of(Map.of(
                "fileName", "metrics.xlsx",
                "container", "sandbox",
                "blobName", "uploads/object.xlsx",
                "contentType", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"));

        handler.handle(SessionCommand.sendMessage("s-1", "u-1", "analyze", null, files));

        verify(sandboxService).uploadFiles(eq("s-1"), eq("u-1"), argThat(pending -> {
            PendingFile file = pending.getFirst();
            return "metrics.xlsx".equals(file.fileName())
                    && "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet".equals(file.contentType());
        }));
    }

    @Test
    void rejectsCrossUserSendBeforeUploadingSandboxAttachments() {
        var sessionManager = mock(AgentSessionManager.class);
        var ownershipRegistry = mock(SessionOwnershipRegistry.class);
        var eventPublisher = mock(EventPublisher.class);
        var sandboxService = mock(SandboxService.class);
        doThrow(new SecurityException("session does not belong to caller"))
                .when(sessionManager).getSession("victim-session", null, "attacker-user");
        var sessionDependencies = new SessionCommandDependencies(sessionManager, null, ownershipRegistry,
                sandboxService, eventPublisher, null, null, null, null);
        var handler = new InProcessCommandHandler(sessionDependencies,
                new CommandRpcDependencies(null, null, null, null, null));
        var files = List.of(Map.of(
                "fileName", "payload.xlsx",
                "container", "sandbox",
                "blobName", "uploads/payload.xlsx",
                "contentType", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"));

        handler.handle(SessionCommand.sendMessage(
                "victim-session", "attacker-user", "analyze", null, files));

        verify(sandboxService, never()).uploadFiles(any(), any(), any());
        verify(eventPublisher).publish(eq("victim-session"),
                argThat(event -> event instanceof SseErrorEvent error
                        && "session does not belong to caller".equals(error.message)));
    }

    @Test
    void injectsTaskNotificationIntoTheOwningSession() {
        var sessionManager = mock(AgentSessionManager.class);
        var ownershipRegistry = mock(SessionOwnershipRegistry.class);
        var asyncToolTaskService = mock(AsyncToolTaskService.class);
        var session = mock(InProcessAgentSession.class);
        when(sessionManager.getSession("s-1", null, "u-1")).thenReturn(session);
        when(asyncToolTaskService.claimNotificationDelivery("task-1")).thenReturn(Boolean.TRUE);
        var handler = new InProcessCommandHandler(
                new SessionCommandDependencies(sessionManager, null, ownershipRegistry, null, null, null, null, asyncToolTaskService, null),
                new CommandRpcDependencies(null, null, null, null, null));

        handler.handle(SessionCommand.taskNotification("s-1", "u-1", "task-1", "generate_video", "completed", "<task-notification/>"));

        verify(session).notifyTask("task-1", "completed", "generate_video", "<task-notification/>");
    }

    @Test
    void skipsTaskNotificationWhoseDeliveryWasAlreadyClaimed() {
        var sessionManager = mock(AgentSessionManager.class);
        var asyncToolTaskService = mock(AsyncToolTaskService.class);
        when(asyncToolTaskService.claimNotificationDelivery("task-1")).thenReturn(Boolean.FALSE);
        var handler = new InProcessCommandHandler(
                new SessionCommandDependencies(sessionManager, null, mock(SessionOwnershipRegistry.class), null, null, null, null, asyncToolTaskService, null),
                new CommandRpcDependencies(null, null, null, null, null));

        handler.handle(SessionCommand.taskNotification("s-1", "u-1", "task-1", "generate_video", "completed", "<task-notification/>"));

        verify(sessionManager, never()).getSession(any(), any(), any());
    }

    @Test
    void failedTaskNotificationGoesBackToTheRetrySweepWithoutErroringTheSession() {
        var sessionManager = mock(AgentSessionManager.class);
        var eventPublisher = mock(EventPublisher.class);
        var asyncToolTaskService = mock(AsyncToolTaskService.class);
        when(asyncToolTaskService.claimNotificationDelivery("task-1")).thenReturn(Boolean.TRUE);
        doThrow(new RuntimeException("rebuild failed")).when(sessionManager).getSession("s-1", null, "u-1");
        var handler = new InProcessCommandHandler(
                new SessionCommandDependencies(sessionManager, null, mock(SessionOwnershipRegistry.class), null, eventPublisher, null, null, asyncToolTaskService, null),
                new CommandRpcDependencies(null, null, null, null, null));

        handler.handle(SessionCommand.taskNotification("s-1", "u-1", "task-1", "generate_video", "completed", "<task-notification/>"));

        verify(asyncToolTaskService).releaseNotificationDelivery("task-1");
        // a transient failure on work the user never asked about directly must not flip their chat into an error state
        verify(eventPublisher, never()).publish(any(), any());
    }

    @Test
    void publishesIdleWhenCancelTurnIsAcknowledged() {
        var sessionManager = mock(AgentSessionManager.class);
        var ownershipRegistry = mock(SessionOwnershipRegistry.class);
        var eventPublisher = mock(EventPublisher.class);
        var session = mock(InProcessAgentSession.class);
        when(sessionManager.getSession("s-1")).thenReturn(session);
        var sessionDependencies = new SessionCommandDependencies(sessionManager, null, ownershipRegistry, null, eventPublisher, null, null, null, null);
        var rpcDependencies = new CommandRpcDependencies(null, null, null, null, null);
        var handler = new InProcessCommandHandler(sessionDependencies, rpcDependencies);

        handler.handle(SessionCommand.cancelTurn("s-1", "u-1"));

        verify(session).cancelTurn();
        verify(eventPublisher).publish(eq("s-1"),
                argThat(event -> event instanceof SseStatusChangeEvent status && status.status == SessionStatus.IDLE));
    }

    @Test
    void a2aResumeRpcPreservesCallerIdentity() {
        var sessionManager = mock(AgentSessionManager.class);
        var ownershipRegistry = mock(SessionOwnershipRegistry.class);
        var a2aService = mock(ServerA2AService.class);
        var sessionDependencies = new SessionCommandDependencies(sessionManager, null, ownershipRegistry,
                null, null, null, null, null, null);
        var rpcDependencies = new CommandRpcDependencies(null, null, a2aService, null, null);
        var handler = new InProcessCommandHandler(sessionDependencies, rpcDependencies);
        when(a2aService.resumeTaskOnOwner(any(Message.class), eq("caller-1")))
                .thenReturn(new ai.core.api.a2a.Task());
        var message = Message.user("approve");
        message.taskId = "task-1";
        var command = new SessionCommand(CommandType.A2A_RESUME_TASK, "session-1", "caller-1",
                JsonUtil.toJson(message), null);

        handler.handle(command);

        verify(a2aService).resumeTaskOnOwner(argThat(value -> "task-1".equals(value.taskId)), eq("caller-1"));
    }

    @Test
    void dynamicSkillRpcPreservesCallerIdentity() {
        var sessionManager = mock(AgentSessionManager.class);
        when(sessionManager.loadSkills("session-1", List.of("skill-1"), "caller-1"))
                .thenReturn(List.of("Admin/skill-1"));
        when(sessionManager.unloadSkills("session-1", List.of("skill-1"), "caller-1"))
                .thenReturn(List.of());
        var sessionDependencies = new SessionCommandDependencies(sessionManager, null,
                mock(SessionOwnershipRegistry.class), null, null, null, null, null, null);
        var rpcDependencies = new CommandRpcDependencies(null, null, null, null, null);
        var handler = new InProcessCommandHandler(sessionDependencies, rpcDependencies);
        var payload = JsonUtil.toJson(Map.of("skillIds", List.of("skill-1")));

        handler.handle(SessionCommand.loadSkills("session-1", "caller-1", payload, null));
        handler.handle(SessionCommand.unloadSkills("session-1", "caller-1", payload, null));

        verify(sessionManager).loadSkills("session-1", List.of("skill-1"), "caller-1");
        verify(sessionManager).unloadSkills("session-1", List.of("skill-1"), "caller-1");
    }

    @Test
    void emptyDynamicSkillLoadRpcStillPreservesCallerForSessionAuthorization() {
        var sessionManager = mock(AgentSessionManager.class);
        var sessionDependencies = new SessionCommandDependencies(sessionManager, null,
                mock(SessionOwnershipRegistry.class), null, null, null, null, null, null);
        var rpcDependencies = new CommandRpcDependencies(null, null, null, null, null);
        var handler = new InProcessCommandHandler(sessionDependencies, rpcDependencies);
        var payload = JsonUtil.toJson(Map.of("skillIds", List.of()));

        handler.handle(SessionCommand.loadSkills("session-1", "caller-1", payload, null));

        verify(sessionManager).loadSkills("session-1", List.of(), "caller-1");
    }

    @Test
    void cancelInvocationRpcInvokesRegisteredHandlerWithoutTouchingSessionActivity() {
        var sessionManager = mock(AgentSessionManager.class);
        var sessionDependencies = new SessionCommandDependencies(sessionManager, null,
                mock(SessionOwnershipRegistry.class), null, null, null, null, null, null);
        var rpcDependencies = new CommandRpcDependencies(null, null, null, null, null);
        var handler = new InProcessCommandHandler(sessionDependencies, rpcDependencies);
        handler.setAsyncInvocationCancelHandler("inv-1"::equals);

        var response = handler.handleRpc(SessionCommand.cancelInvocation("inv-1", "run-1", "req-1"));

        var parsed = RpcClient.parseResponse(response, Map.class);
        assertEquals(Boolean.TRUE, parsed.get("cancelled"));
        verify(sessionManager, never()).touchActivity(any());
    }

    @Test
    void cancelAgentRunRpcInvokesRegisteredHandlerWithoutTouchingSessionActivity() {
        var sessionManager = mock(AgentSessionManager.class);
        var sessionDependencies = new SessionCommandDependencies(sessionManager, null,
                mock(SessionOwnershipRegistry.class), null, null, null, null, null, null);
        var rpcDependencies = new CommandRpcDependencies(null, null, null, null, null);
        var handler = new InProcessCommandHandler(sessionDependencies, rpcDependencies);
        handler.setAgentRunCancelHandler("run-1"::equals);

        var response = handler.handleRpc(SessionCommand.cancelAgentRun("run-1", "req-1"));

        var parsed = RpcClient.parseResponse(response, Map.class);
        assertEquals(Boolean.TRUE, parsed.get("cancelled"));
        verify(sessionManager, never()).touchActivity(any());
    }
}
