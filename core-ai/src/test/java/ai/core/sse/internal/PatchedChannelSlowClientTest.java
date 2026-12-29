package ai.core.sse.internal;

import core.framework.internal.web.request.RequestImpl;
import io.undertow.Undertow;
import io.undertow.server.HttpServerExchange;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Runs the channel on a real socket with a client that stops reading, which mocks cannot reproduce:
 * the bytes left in a half-written buffer decide whether the client sees a whole event or a torn one.
 */
class PatchedChannelSlowClientTest {
    private static final int EVENT_LIMIT = 100_000;
    private static final String NOTICE = "{\"error\":\"too slow\"}";
    private static final String EVENT = "{\"text\":\"" + "x".repeat(1000) + "\"}";

    private final CompletableFuture<Boolean> overflowed = new CompletableFuture<>();
    private Undertow server;

    @BeforeEach
    void setUp() {
        server = Undertow.builder().addHttpListener(0, "127.0.0.1", this::handle).build();
        server.start();
    }

    @AfterEach
    void tearDown() {
        server.stop();
    }

    @Test
    void overflowEndsWithWholeEventsAndTheOverflowNotice() throws Exception {
        try (var socket = new Socket()) {
            socket.setReceiveBufferSize(8 * 1024);
            socket.setSoTimeout(20_000);
            var address = (InetSocketAddress) server.getListenerInfo().getFirst().getAddress();
            socket.connect(new InetSocketAddress(InetAddress.getLoopbackAddress(), address.getPort()));
            socket.getOutputStream().write("GET / HTTP/1.0\r\n\r\n".getBytes(StandardCharsets.US_ASCII));

            assertTrue(overflowed.get(30, TimeUnit.SECONDS), "the client never read, so the channel must overflow");
            var events = events(new String(socket.getInputStream().readAllBytes(), StandardCharsets.UTF_8));

            assertTrue(events.size() > 1, "events sent before the overflow must arrive");
            assertEquals("data: " + NOTICE, events.getLast());
            for (var event : events.subList(0, events.size() - 1)) {
                assertEquals("data: " + EVENT, event);
            }
        }
    }

    private List<String> events(String response) {
        var body = response.substring(response.indexOf("\r\n\r\n") + 4);
        assertTrue(body.endsWith("\n\n"), "the stream ended inside an event: ..." + body.substring(Math.max(0, body.length() - 80)));
        return Arrays.asList(body.split("\n\n"));
    }

    private void handle(HttpServerExchange exchange) {
        exchange.setPersistent(false);
        var sink = exchange.getResponseChannel();
        var request = Mockito.mock(RequestImpl.class);
        Mockito.when(request.path()).thenReturn("/");
        Mockito.when(request.clientIP()).thenReturn("127.0.0.1");
        var channel = new PatchedChannelImpl<>(exchange, sink, new PatchedServerSentEventContextImpl<>(), null, "ref", request);
        channel.setOverflowData(NOTICE);
        sink.getWriteSetter().set(channel.writeListener);
        exchange.dispatch(() -> {
            try {
                sink.flush();
            } catch (IOException e) {
                overflowed.completeExceptionally(e);
                return;
            }
            for (int i = 0; i < EVENT_LIMIT; i++) {
                if (!channel.sendRawData(EVENT)) {
                    overflowed.complete(Boolean.TRUE);
                    return;
                }
            }
            overflowed.complete(Boolean.FALSE);
        });
    }
}
