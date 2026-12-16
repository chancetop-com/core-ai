package ai.core.server.web.sse;

import ai.core.api.server.session.SessionStatus;
import ai.core.api.server.session.sse.SseBaseEvent;
import ai.core.api.server.session.sse.SseErrorEvent;
import ai.core.api.server.session.sse.SseStatusChangeEvent;
import ai.core.api.server.session.sse.SseTaskStatusEvent;
import ai.core.api.server.session.sse.SseTurnCompleteEvent;
import ai.core.server.apiuser.ApiUserQuotaService;
import ai.core.server.messaging.CommandPublisher;
import ai.core.server.messaging.SessionCommand;
import ai.core.server.messaging.SessionOwnershipRegistry;
import ai.core.server.session.SessionRegistry;
import ai.core.server.web.auth.AuthContext;
import core.framework.web.Request;
import core.framework.web.WebContext;
import core.framework.web.exception.NotFoundException;
import core.framework.web.sse.Channel;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AgentMessageStreamChannelListenerTest {
    @Test
    void remoteSubscriptionSkipsOldCompletionAndKeepsLiveNotificationsAndNewFailure() {
        var listener = new InternalSessionEventChannelListener();
        listener.hubRegistry = new SessionEventHubRegistry();
        var hub = listener.hubRegistry.getOrCreate("s-1");
        hub.beginMessage("first");
        var previous = new SseTurnCompleteEvent();
        previous.output = "old answer";
        hub.publish(previous);
        var request = mock(Request.class);
        when(request.queryParams()).thenReturn(Map.of("session_id", "s-1", "after", "0", "stream_id", "second"));
        var relay = channel();
        when(relay.send(any(), any())).thenReturn(Boolean.TRUE);
        try {
            listener.onConnect(request, relay, null);
            var task = new SseTaskStatusEvent();
            hub.publish(task);
            hub.beginMessage("second");
            var error = new SseErrorEvent();
            error.message = "failed before running";
            hub.publish(error);
            verify(relay, timeout(2000)).send("3", error);
            verify(relay).send("2", task);
            verify(relay, never()).send(any(), eq(previous));
        } finally {
            hub.close();
        }
    }

    @Test
    void sendingAnotherMessageDoesNotReplayThePreviousFailureButReconnectingDoes() {
        var listener = listener();
        var owners = mock(SessionOwnershipRegistry.class);
        when(owners.getOwner("s-1")).thenReturn("owner");
        when(owners.getHostname()).thenReturn("owner");
        var registry = new SessionEventHubRegistry();
        var hub = registry.getOrCreate("s-1");
        var service = new SessionChannelService(registry, owners, null, "", new ChannelService());
        listener.sessionChannelService = service;
        var error = new SseErrorEvent();
        error.message = "Sandbox CR not found";
        hub.publish(error);
        var failed = new SseStatusChangeEvent();
        failed.status = SessionStatus.ERROR;
        hub.publish(failed);
        var reconnect = channel();
        var next = channel();
        when(reconnect.send(any(), any())).thenReturn(Boolean.TRUE);
        when(next.send(any(), any())).thenReturn(Boolean.TRUE);
        var complete = new SseTurnCompleteEvent();
        complete.output = "hello";
        doAnswer(invocation -> {
            for (int i = 0; i < 100 && !service.hasHealthyRelay("s-1"); i++) Thread.sleep(10);
            assertTrue(service.hasHealthyRelay("s-1"));
            SessionCommand command = invocation.getArgument(0);
            hub.beginMessage(command.requestId());
            var running = new SseStatusChangeEvent();
            running.status = SessionStatus.RUNNING;
            hub.publish(running);
            hub.publish(complete);
            return null;
        }).when(listener.commandPublisher).publish(any());

        try {
            service.connect(reconnect, "s-1");
            verify(reconnect, timeout(2000)).send("2", failed);
            verify(reconnect).send("1", error);
            listener.onConnect(request("s-1"), next, null);
            verify(next, timeout(2000)).send("4", complete);
            verify(next, never()).send(any(), eq(error));
            verify(next, never()).send(any(), eq(failed));
        } finally {
            service.stop();
        }
    }

    @Test
    void validatesAuthenticatedOwnerBeforeConnectingAndPublishing() {
        var listener = listener();
        var request = request("s-1");
        var channel = channel();

        listener.onConnect(request, channel, null);

        var ordered = inOrder(listener.sessionRegistry, listener.sessionChannelService, channel,
                listener.commandPublisher);
        ordered.verify(listener.sessionRegistry).requireAccessible("s-1", "user-1");
        var streamId = ArgumentCaptor.forClass(String.class);
        ordered.verify(listener.sessionChannelService).connect(eq(channel), eq("s-1"), streamId.capture());
        ordered.verify(channel).join("s-1");
        var command = ArgumentCaptor.forClass(SessionCommand.class);
        ordered.verify(listener.commandPublisher).publish(command.capture());
        assertEquals("s-1", command.getValue().sessionId());
        assertEquals("user-1", command.getValue().userId());
        assertFalse(streamId.getValue().isBlank());
        assertEquals(streamId.getValue(), command.getValue().requestId());
        verify(listener.apiUserQuotaService).checkQuota("user-1");
    }

    @Test
    void missingSessionDoesNotConnectOrPublish() {
        var listener = listener();
        var request = request("missing");
        var channel = channel();
        when(listener.sessionRegistry.requireAccessible("missing", "user-1"))
                .thenThrow(new NotFoundException("session not found"));

        assertThrows(NotFoundException.class, () -> listener.onConnect(request, channel, null));

        verify(listener.sessionChannelService, never()).connect(any(), any(), any());
        verify(channel, never()).join(any());
        verify(listener.commandPublisher, never()).publish(any());
    }

    private AgentMessageStreamChannelListener listener() {
        var listener = new AgentMessageStreamChannelListener();
        listener.sessionRegistry = mock(SessionRegistry.class);
        listener.sessionChannelService = mock(SessionChannelService.class);
        listener.commandPublisher = mock(CommandPublisher.class);
        listener.webContext = mock(WebContext.class);
        listener.apiUserQuotaService = mock(ApiUserQuotaService.class);
        when(listener.webContext.get(AuthContext.USER_ID_KEY)).thenReturn("user-1");
        return listener;
    }

    private Request request(String sessionId) {
        var request = mock(Request.class);
        when(request.queryParams()).thenReturn(Map.of("agent-session-id", sessionId));
        when(request.body()).thenReturn(Optional.of(
                "{\"message\":\"hello\"}".getBytes(StandardCharsets.UTF_8)));
        return request;
    }

    @SuppressWarnings("unchecked")
    private Channel<SseBaseEvent> channel() {
        var channel = (Channel<SseBaseEvent>) mock(Channel.class);
        when(channel.context()).thenReturn(mock(Channel.Context.class));
        return channel;
    }
}
