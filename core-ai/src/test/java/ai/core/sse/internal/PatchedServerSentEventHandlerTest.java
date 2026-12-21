package ai.core.sse.internal;

import core.framework.http.HTTPMethod;
import core.framework.internal.log.LogManager;
import core.framework.internal.web.HTTPHandler;
import core.framework.internal.web.request.RequestImpl;
import io.undertow.server.HttpServerExchange;
import io.undertow.util.HeaderMap;
import io.undertow.util.Headers;
import io.undertow.util.HttpString;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;
import org.mockito.Mockito;
import org.xnio.XnioIoThread;
import org.xnio.channels.StreamSinkChannel;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PatchedServerSentEventHandlerTest {
    private static final HttpString POST = new HttpString("POST");
    private PatchedServerSentEventHandler handler;

    @BeforeEach
    void setUp() {
        handler = new PatchedServerSentEventHandler(null, null, null);
        handler.add(HTTPMethod.POST, "/api/gateway/v1/chat/completions", Object.class, (request, channel, lastEventId) -> {
        }, new PatchedServerSentEventContextImpl<>());
        handler.add(HTTPMethod.POST, "/api/cli/v1/chat/completions", Object.class, (request, channel, lastEventId) -> {
        }, new PatchedServerSentEventContextImpl<>());
        handler.requireEventStreamAccept(HTTPMethod.POST, "/api/gateway/v1/chat/completions");
    }

    @Test
    void acceptGatedRouteRequiresEventStreamAccept() {
        assertTrue(handler.check(POST, "/api/gateway/v1/chat/completions", headers("text/event-stream")));
        assertTrue(handler.check(POST, "/api/gateway/v1/chat/completions", headers("application/json, text/event-stream")));
        assertFalse(handler.check(POST, "/api/gateway/v1/chat/completions", headers("application/json")));
        assertFalse(handler.check(POST, "/api/gateway/v1/chat/completions", headers(null)));
    }

    @Test
    void nonGatedRouteAcceptsAnyRequest() {
        assertTrue(handler.check(POST, "/api/cli/v1/chat/completions", headers("application/json")));
        assertTrue(handler.check(POST, "/api/cli/v1/chat/completions", headers(null)));
    }

    @Test
    void unknownRouteIsRejected() {
        assertFalse(handler.check(POST, "/api/unknown", headers("text/event-stream")));
    }

    @Test
    void bodyStreamGatedRouteAcceptsRequestsWithoutEventStreamAccept() {
        handler.add(HTTPMethod.POST, "/api/gateway/v1/messages", Object.class, (request, channel, lastEventId) -> {
        }, new PatchedServerSentEventContextImpl<>());
        handler.requireBodyStreamFlag(HTTPMethod.POST, "/api/gateway/v1/messages");

        assertTrue(handler.check(POST, "/api/gateway/v1/messages", headers("application/json")));
        assertTrue(handler.check(POST, "/api/gateway/v1/messages", headers(null)));
    }

    @Test
    void requestsStreamReadsTheTopLevelStreamFlag() {
        assertTrue(PatchedServerSentEventHandler.requestsStream(bytes("{\"model\":\"m\",\"stream\":true}")));
        assertTrue(PatchedServerSentEventHandler.requestsStream(bytes("{\"stream\": true, \"messages\": []}")));
        assertFalse(PatchedServerSentEventHandler.requestsStream(bytes("{\"model\":\"m\",\"stream\":false}")));
        assertFalse(PatchedServerSentEventHandler.requestsStream(bytes("{\"messages\":[{\"stream\":true}]}")));
        assertFalse(PatchedServerSentEventHandler.requestsStream(bytes("{\"model\":\"m\"}")));
        assertFalse(PatchedServerSentEventHandler.requestsStream(bytes("[{\"stream\":true}]")));
        assertFalse(PatchedServerSentEventHandler.requestsStream(bytes("{\"model\":")));
        assertFalse(PatchedServerSentEventHandler.requestsStream(bytes("not-json")));
        assertFalse(PatchedServerSentEventHandler.requestsStream(new byte[0]));
        assertFalse(PatchedServerSentEventHandler.requestsStream((byte[]) null));
    }

    @Test
    void bodyStreamGatedRouteFallsThroughToHttpHandlerForNonStreamingBody() {
        var gated = bodyStreamGatedHandler(false);
        var fallback = Mockito.mock(HTTPHandler.class);
        gated.httpHandler = fallback;
        var exchange = exchange("/api/gateway/v1/messages");

        gated.handleRequest(exchange);

        Mockito.verify(fallback).handleRequest(exchange);
        Mockito.verify(exchange, Mockito.never()).getResponseChannel();
        assertNull(exchange.getResponseHeaders().getFirst(Headers.CONTENT_TYPE));
    }

    @Test
    void bodyStreamGatedRouteStartsSseStreamWhenBodyStreams() throws Exception {
        var gated = bodyStreamGatedHandler(true);
        var fallback = Mockito.mock(HTTPHandler.class);
        gated.httpHandler = fallback;
        var exchange = exchange("/api/gateway/v1/messages");
        var sink = Mockito.mock(StreamSinkChannel.class);
        Mockito.when(sink.flush()).thenReturn(Boolean.TRUE);
        Mockito.when(exchange.getResponseChannel()).thenReturn(sink);

        gated.handleRequest(exchange);

        assertEquals("text/event-stream", exchange.getResponseHeaders().getFirst(Headers.CONTENT_TYPE));
        Mockito.verify(fallback, Mockito.never()).handleRequest(exchange);
    }

    @Test
    void sendErrorAndCloseStopsWhenSinkMakesNoProgress() throws Exception {
        var exchange = Mockito.mock(HttpServerExchange.class);
        var sink = Mockito.mock(StreamSinkChannel.class);
        stubIoThread(sink);
        Mockito.when(exchange.isResponseComplete()).thenReturn(Boolean.FALSE);

        var writeCalls = new AtomicInteger();
        Mockito.when(sink.write(ArgumentMatchers.any(ByteBuffer.class))).thenAnswer(invocation -> {
            // socket send buffer is full, the error message cannot be delivered
            if (writeCalls.incrementAndGet() > 5) throw new IllegalStateException("error write loop kept writing after the sink made no progress");
            return 0;
        });

        handler.sendErrorAndClose(channel(exchange, sink), sink, "data: error\n\n");

        assertEquals(1, writeCalls.get(), "error write loop must stop as soon as the sink made no progress");
        Mockito.verify(exchange).endExchange();
    }

    @Test
    void sendErrorAndCloseWritesWholeMessageWhenSinkAccepts() throws Exception {
        var exchange = Mockito.mock(HttpServerExchange.class);
        var sink = Mockito.mock(StreamSinkChannel.class);
        stubIoThread(sink);
        Mockito.when(exchange.isResponseComplete()).thenReturn(Boolean.FALSE);

        var delivered = new StringBuilder();
        Mockito.when(sink.write(ArgumentMatchers.any(ByteBuffer.class))).thenAnswer(invocation -> {
            var buffer = invocation.getArgument(0, ByteBuffer.class);
            var bytes = new byte[buffer.remaining()];
            buffer.get(bytes);
            delivered.append(new String(bytes, StandardCharsets.UTF_8));
            return bytes.length;
        });

        handler.sendErrorAndClose(channel(exchange, sink), sink, "data: error\n\n");

        assertEquals("data: error\n\n", delivered.toString());
        Mockito.verify(sink).flush();
    }

    private void stubIoThread(StreamSinkChannel sink) {
        var ioThread = Mockito.mock(XnioIoThread.class);
        Mockito.when(sink.getIoThread()).thenReturn(ioThread);
        Mockito.doAnswer(invocation -> {
            invocation.getArgument(0, Runnable.class).run();
            return null;
        }).when(ioThread).execute(ArgumentMatchers.any(Runnable.class));
    }

    private PatchedChannelImpl<Object> channel(HttpServerExchange exchange, StreamSinkChannel sink) {
        var request = Mockito.mock(RequestImpl.class);
        Mockito.when(request.path()).thenReturn("/api/sessions/events");
        Mockito.when(request.clientIP()).thenReturn("127.0.0.1");
        return new PatchedChannelImpl<>(exchange, sink, new PatchedServerSentEventContextImpl<>(), null, "ref", request);
    }

    private PatchedServerSentEventHandler bodyStreamGatedHandler(boolean stream) {
        var gated = new PatchedServerSentEventHandler(Mockito.mock(LogManager.class), null, null) {
            @Override
            boolean bodyRequestsStream(HttpServerExchange exchange) {
                return stream;
            }
        };
        gated.add(HTTPMethod.POST, "/api/gateway/v1/messages", Object.class, (request, channel, lastEventId) -> {
        }, new PatchedServerSentEventContextImpl<>());
        gated.requireBodyStreamFlag(HTTPMethod.POST, "/api/gateway/v1/messages");
        return gated;
    }

    private HttpServerExchange exchange(String path) {
        var exchange = Mockito.mock(HttpServerExchange.class);
        Mockito.when(exchange.getRequestMethod()).thenReturn(POST);
        Mockito.when(exchange.getRequestPath()).thenReturn(path);
        Mockito.when(exchange.getResponseHeaders()).thenReturn(new HeaderMap());
        Mockito.doAnswer(invocation -> {
            invocation.getArgument(0, Runnable.class).run();
            return exchange;
        }).when(exchange).dispatch(ArgumentMatchers.any(Runnable.class));
        return exchange;
    }

    private byte[] bytes(String body) {
        return body.getBytes(StandardCharsets.UTF_8);
    }

    private HeaderMap headers(String accept) {
        var headers = new HeaderMap();
        if (accept != null) headers.put(Headers.ACCEPT, accept);
        return headers;
    }
}
