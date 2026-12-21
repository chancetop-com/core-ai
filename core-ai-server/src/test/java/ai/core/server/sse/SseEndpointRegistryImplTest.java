package ai.core.server.sse;

import ai.core.server.gateway.GatewayChatCompletionsSseEvent;
import ai.core.server.gateway.GatewayMessagesSseEvent;
import ai.core.server.gateway.GatewayResponsesSseEvent;
import ai.core.sse.PatchedServerSentEventConfig;
import core.framework.http.HTTPMethod;
import core.framework.web.Request;
import core.framework.web.sse.Channel;
import core.framework.web.sse.ChannelListener;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;

/**
 * @author stephen
 */
class SseEndpointRegistryImplTest {
    @Test
    void registersGatewayRouteWithListenerAndEventStreamAcceptGate() {
        var config = mock(PatchedServerSentEventConfig.class);
        var registry = new SseEndpointRegistryImpl(config);
        var chatCompletionsListener = new GatewayChatCompletionsListener();

        registry.register(HTTPMethod.POST, "/api/gateway/v1/chat/completions", GatewayChatCompletionsSseEvent.class, chatCompletionsListener, SseRouteGate.EVENT_STREAM_ACCEPT);

        verify(config).listen(HTTPMethod.POST, "/api/gateway/v1/chat/completions", GatewayChatCompletionsSseEvent.class, chatCompletionsListener);
        verify(config).requireEventStreamAccept(HTTPMethod.POST, "/api/gateway/v1/chat/completions");
        verify(config, never()).requireBodyStreamFlag(HTTPMethod.POST, "/api/gateway/v1/chat/completions");
    }

    @Test
    void registersGatewayRouteWithBodyStreamGate() {
        var config = mock(PatchedServerSentEventConfig.class);
        var registry = new SseEndpointRegistryImpl(config);
        var messagesListener = new GatewayMessagesListener();

        registry.register(HTTPMethod.POST, "/api/gateway/v1/messages", GatewayMessagesSseEvent.class, messagesListener, SseRouteGate.BODY_STREAM_FLAG);

        verify(config).listen(HTTPMethod.POST, "/api/gateway/v1/messages", GatewayMessagesSseEvent.class, messagesListener);
        verify(config).requireBodyStreamFlag(HTTPMethod.POST, "/api/gateway/v1/messages");
        verify(config, never()).requireEventStreamAccept(HTTPMethod.POST, "/api/gateway/v1/messages");
    }

    @Test
    void doesNotGateRoutesThatAlwaysTakeOver() {
        var config = mock(PatchedServerSentEventConfig.class);
        var registry = new SseEndpointRegistryImpl(config);
        var listener = new GatewayResponsesListener();

        registry.register(HTTPMethod.POST, "/api/test/events", GatewayResponsesSseEvent.class, listener, SseRouteGate.ALWAYS);

        verify(config).listen(HTTPMethod.POST, "/api/test/events", GatewayResponsesSseEvent.class, listener);
        verify(config, never()).requireEventStreamAccept(HTTPMethod.POST, "/api/test/events");
        verify(config, never()).requireBodyStreamFlag(HTTPMethod.POST, "/api/test/events");
    }

    @Test
    void rejectsDuplicateMethodAndPathBeforeDelegatingAgain() {
        var config = mock(PatchedServerSentEventConfig.class);
        var registry = new SseEndpointRegistryImpl(config);
        var listener = new GatewayChatCompletionsListener();
        registry.register(HTTPMethod.POST, "/api/gateway/v1/chat/completions", GatewayChatCompletionsSseEvent.class, listener, SseRouteGate.BODY_STREAM_FLAG);

        assertThrows(IllegalStateException.class, () -> registry.register(HTTPMethod.POST, "/api/gateway/v1/chat/completions", GatewayResponsesSseEvent.class, new GatewayResponsesListener(), SseRouteGate.BODY_STREAM_FLAG));

        verify(config, times(1)).listen(HTTPMethod.POST, "/api/gateway/v1/chat/completions", GatewayChatCompletionsSseEvent.class, listener);
        verify(config, times(1)).requireBodyStreamFlag(HTTPMethod.POST, "/api/gateway/v1/chat/completions");
        verifyNoMoreInteractions(config);
    }

    private static final class GatewayChatCompletionsListener implements ChannelListener<GatewayChatCompletionsSseEvent> {
        @Override
        public void onConnect(Request request, Channel<GatewayChatCompletionsSseEvent> channel, String lastEventId) {
        }
    }

    private static final class GatewayMessagesListener implements ChannelListener<GatewayMessagesSseEvent> {
        @Override
        public void onConnect(Request request, Channel<GatewayMessagesSseEvent> channel, String lastEventId) {
        }
    }

    private static final class GatewayResponsesListener implements ChannelListener<GatewayResponsesSseEvent> {
        @Override
        public void onConnect(Request request, Channel<GatewayResponsesSseEvent> channel, String lastEventId) {
        }
    }
}
