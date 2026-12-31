package ai.core.llm.providers;

import ai.core.agent.CancellationException;
import ai.core.llm.LLMProviderConfig;
import ai.core.llm.ResponseFormatRejection;
import ai.core.llm.domain.CompletionRequest;
import ai.core.llm.domain.FinishReason;
import ai.core.llm.domain.Message;
import ai.core.llm.domain.ResponseFormat;
import ai.core.llm.domain.RoleType;
import ai.core.llm.streaming.DefaultStreamingCallback;
import ai.core.llm.streaming.StreamingCallback;
import ai.core.utils.JsonUtil;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import core.framework.http.HTTPClientException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * @author stephen
 */
class LiteLLMResponsesBridgeRetryTest {
    private static CompletionRequest request() {
        return CompletionRequest.of(List.of(Message.of(RoleType.USER, "hi")), List.of(), 0.0, "responses/gpt-5-mini", "test");
    }

    private static void statusOnly(HttpExchange exchange, int status) throws IOException {
        exchange.sendResponseHeaders(status, -1);
        exchange.close();
    }

    private static void jsonError(HttpExchange exchange, int status, String body, String requestId) throws IOException {
        var bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        if (requestId != null) {
            exchange.getResponseHeaders().set("x-request-id", requestId);
        }
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }

    private static void sse(HttpExchange exchange, String... events) throws IOException {
        exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
        exchange.sendResponseHeaders(200, 0);
        try (OutputStream out = exchange.getResponseBody()) {
            for (var event : events) {
                out.write(("data: " + event + "\n\n").getBytes(StandardCharsets.UTF_8));
            }
            out.flush();
        }
    }

    private static void truncatedEvent(HttpExchange exchange, String partial) throws IOException {
        exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
        exchange.sendResponseHeaders(200, 0);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(("data: " + partial).getBytes(StandardCharsets.UTF_8));
            out.flush();
        }
    }

    private HttpServer server;
    private final AtomicInteger requests = new AtomicInteger();

    @AfterEach
    void tearDown() {
        if (server != null) server.stop(0);
    }

    @Test
    void enrichesContextWindowRejectionIntoContextWindowExceededException() {
        var provider = directProvider((exchange, attempt) -> jsonError(
                exchange,
                400,
                "{\"error\":{\"message\":\"This model's maximum context length is 128000 tokens. However, your messages resulted in 150000 tokens.\"}}",
                "req-ctx-123"));

        var error = assertThrows(LLMContextWindowExceededException.class,
                () -> provider.completionStream(request(), new DefaultStreamingCallback()));

        assertTrue(error.getMessage().contains("maximum context length"), error.getMessage());
        assertTrue(error.getMessage().contains("request_id=req-ctx-123"), error.getMessage());
        assertEquals(2, requests.get(), "one SSE attempt plus one body read, never retried");
    }

    @Test
    void surfacesResponseFormatRejectionWithoutRedundantRetry() {
        var provider = directProvider((exchange, attempt) -> jsonError(
                exchange,
                400,
                "{\"error\":{\"message\":\"tools and text.format are not supported together\"}}",
                "req-fmt-1"));
        var req = request();
        req.responseFormat = ResponseFormat.jsonObject();

        var error = assertThrows(HTTPClientException.class,
                () -> provider.completionStream(req, new DefaultStreamingCallback()));

        assertTrue(ResponseFormatRejection.matches(error), error.getMessage());
        assertEquals(1, requests.get(), "response format rejection must fail immediately without retrying");
    }

    @Test
    void failsImmediatelyOnNonRetryable400WithoutResponseFormat() {
        var provider = directProvider((exchange, attempt) -> jsonError(
                exchange,
                400,
                "{\"error\":{\"message\":\"invalid parameter: temperature\"}}",
                "req-400"));

        var error = assertThrows(LLMStreamException.class,
                () -> provider.completionStream(request(), new DefaultStreamingCallback()));

        assertTrue(error.getMessage().contains("statusCode=400"), error.getMessage());
        assertTrue(error.getMessage().contains("invalid parameter"), error.getMessage());
        assertEquals(2, requests.get(), "one SSE attempt plus one body read, never retried");
    }

    @Test
    void failsImmediatelyOnNonRetryable401And403() {
        for (int status : List.of(401, 403)) {
            requests.set(0);
            if (server != null) {
                server.stop(0);
                server = null;
            }
            var provider = directProvider((exchange, attempt) -> statusOnly(exchange, status));

            var error = assertThrows(HTTPClientException.class,
                    () -> provider.completionStream(request(), new DefaultStreamingCallback()));

            assertTrue(error.getMessage().contains("statusCode=" + status), error.getMessage());
            assertEquals(1, requests.get(), "status " + status + " must not be retried");
        }
    }

    @Test
    void doesNotRetryAfterPartialOutputWhenStreamEndsWithoutTerminalEvent() {
        var provider = directProvider((exchange, attempt) -> sse(
                exchange,
                "{\"type\":\"response.output_text.delta\",\"delta\":\"partial chunk\"}"));

        var error = assertThrows(RuntimeException.class,
                () -> provider.completionStream(request(), new DefaultStreamingCallback()));

        assertTrue(error.getMessage().contains("partial output"), error.getMessage());
        assertEquals(1, requests.get(), "must never retry after streaming partial output");
    }

    @Test
    void retriesEmptyUnterminatedStreamAndRecoversOnNextAttempt() {
        var provider = gatewayProvider((exchange, attempt) -> {
            if (attempt == 1) {
                sse(exchange);
            } else {
                sse(exchange,
                        "{\"type\":\"response.output_text.delta\",\"delta\":\"recovered\"}",
                        "{\"type\":\"response.completed\",\"response\":{\"status\":\"completed\",\"output\":[{\"type\":\"message\",\"content\":[{\"type\":\"output_text\",\"text\":\"recovered\"}]}]}}");
            }
        }, 5);

        var response = provider.completionStream(request(), new DefaultStreamingCallback());

        assertEquals("recovered", response.choices.getFirst().message.content);
        assertEquals(2, requests.get());
    }

    @Test
    void retriesMidEventTruncationBeforeOutputAndThrowsUnavailableWhenServerGatewayStaysDown() {
        var provider = gatewayProvider((exchange, attempt) -> truncatedEvent(exchange, "{\"type\":\"response.out"), 2);

        var error = assertThrows(LLMUnavailableException.class,
                () -> provider.completionStream(request(), new DefaultStreamingCallback()));

        assertTrue(error.getMessage().contains("core-ai-server"), error.getMessage());
        assertTrue(error.getMessage().contains("mid-event"), error.getMessage());
        assertTrue(requests.get() >= 2, "must retry within server retry budget, requests=" + requests.get());
    }

    @Test
    void cancelsPromptlyDuringRetryBackoff() throws InterruptedException {
        var firstAttemptReached = new CountDownLatch(1);
        var provider = gatewayProvider((exchange, attempt) -> {
            firstAttemptReached.countDown();
            statusOnly(exchange, 503);
        }, 30);
        var cancelled = new AtomicBoolean();
        var callback = new StreamingCallback() {
            @Override
            public void onChunk(String chunk) {
            }

            @Override
            public boolean isCancelled() {
                return cancelled.get();
            }
        };

        var canceller = new Thread(() -> {
            try {
                if (firstAttemptReached.await(5, TimeUnit.SECONDS)) {
                    Thread.sleep(50);
                    cancelled.set(true);
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        canceller.start();

        long startNanos = System.nanoTime();
        assertThrows(CancellationException.class, () -> provider.completionStream(request(), callback));
        long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);
        canceller.join(2000);

        assertTrue(elapsedMs < 1500, "cancellation during retry sleep took too long: " + elapsedMs + "ms");
        assertEquals(1, requests.get());
    }

    @Test
    @SuppressWarnings("unchecked")
    void preservesLengthFinishReasonForIncompleteFunctionCallStream() {
        var state = new LiteLLMResponsesStreamState();
        var callback = new DefaultStreamingCallback();

        state.accept(JsonUtil.fromJson(Map.class, """
                {"type":"response.output_item.added","output_index":0,"item":{"type":"function_call","id":"fc_1","call_id":"call_1","name":"write_file"}}
                """), callback);
        state.accept(JsonUtil.fromJson(Map.class, """
                {"type":"response.function_call_arguments.delta","output_index":0,"item_id":"fc_1","delta":"{\\"content\\":\\"cut"}
                """), callback);
        state.accept(JsonUtil.fromJson(Map.class, """
                {"type":"response.completed","response":{"status":"incomplete","output":[{"type":"function_call","id":"fc_1","call_id":"call_1","name":"write_file","arguments":"{\\"content\\":\\"cut"}]}}
                """), callback);

        var response = state.response();
        assertEquals(FinishReason.LENGTH, response.choices.getFirst().finishReason);
        assertTrue(state.terminated());
        assertFalse(response.choices.getFirst().message.toolCalls.isEmpty());
    }

    @Test
    void detectsServerGatewayAsServerEndpointWithoutChangingServerProxyCheck() {
        assertTrue(LLMRetrySupport.isServerEndpoint("https://uat.example.com/api/gateway/v1/responses"));
        assertTrue(LLMRetrySupport.isServerEndpoint("https://uat.example.com/api/cli/v1/chat/completions"));
        assertTrue(LLMRetrySupport.isServerEndpoint("https://uat.example.com/api/litellm/v1/chat/completions"));
        assertFalse(LLMRetrySupport.isServerEndpoint("https://api.openai.com/v1/responses"));
        assertFalse(LLMRetrySupport.isServerProxyEndpoint("https://uat.example.com/api/gateway/v1/responses"));
    }

    private LiteLLMProvider directProvider(Attempt attempt) {
        return createProvider("/v1/responses", "/v1", attempt, 5);
    }

    private LiteLLMProvider gatewayProvider(Attempt attempt, long retrySeconds) {
        return createProvider("/api/gateway/v1/responses", "/api/cli/v1", attempt, retrySeconds);
    }

    private LiteLLMProvider createProvider(String contextPath, String basePath, Attempt attempt, long retrySeconds) {
        try {
            server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
            server.createContext(contextPath, exchange -> {
                int current = requests.incrementAndGet();
                attempt.handle(exchange, current);
            });
            server.start();
        } catch (IOException e) {
            throw new IllegalStateException("failed to start test server", e);
        }
        var config = new LLMProviderConfig("responses/gpt-5-mini", 0.7, null);
        config.setServerRetrySeconds(retrySeconds);
        var url = "http://127.0.0.1:" + server.getAddress().getPort() + basePath;
        return new LiteLLMProvider(config, url, "test-key");
    }

    @FunctionalInterface
    private interface Attempt {
        void handle(HttpExchange exchange, int attempt) throws IOException;
    }
}
