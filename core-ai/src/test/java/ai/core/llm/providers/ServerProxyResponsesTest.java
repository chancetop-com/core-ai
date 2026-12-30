package ai.core.llm.providers;

import ai.core.agent.ExecutionContext;
import ai.core.llm.LLMProviderConfig;
import ai.core.llm.domain.CompletionRequest;
import ai.core.llm.domain.Message;
import ai.core.llm.domain.RoleType;
import ai.core.llm.streaming.DefaultStreamingCallback;
import ai.core.tool.tools.CaptionImageTool;
import ai.core.utils.JsonUtil;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A provider pointed at the core-ai-server CLI proxy, against a server with the real route table: the proxy
 * serves chat.completions only, the gateway also serves responses, anything else is a 404.
 *
 * @author Xander
 */
class ServerProxyResponsesTest {
    private static final String PIXEL = "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M9QDwADhgGAWjR9awAAAABJRU5ErkJggg==";

    private static void sse(HttpExchange exchange, String... events) throws IOException {
        exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
        exchange.sendResponseHeaders(200, 0);
        try (var out = exchange.getResponseBody()) {
            for (var event : events) {
                out.write(("data: " + event + "\n\n").getBytes(StandardCharsets.UTF_8));
            }
        }
    }

    private final List<Received> received = new CopyOnWriteArrayList<>();
    private HttpServer server;

    @TempDir
    Path tempDir;

    @BeforeEach
    void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", exchange -> {
            var body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            var path = exchange.getRequestURI().getPath();
            received.add(new Received(path, exchange.getRequestHeaders().getFirst("Authorization"), body));
            switch (path) {
                case "/api/cli/v1/chat/completions" -> sse(exchange,
                        "{\"choices\":[{\"delta\":{\"role\":\"assistant\",\"content\":\"chat reply\"}}]}",
                        "{\"choices\":[{\"delta\":{},\"finish_reason\":\"stop\"}]}",
                        "[DONE]");
                case "/api/gateway/v1/responses" -> sse(exchange,
                        "{\"type\":\"response.output_text.delta\",\"delta\":\"a red square\"}",
                        "{\"type\":\"response.completed\",\"response\":{\"status\":\"completed\",\"output\":[{\"type\":\"message\","
                                + "\"content\":[{\"type\":\"output_text\",\"text\":\"a red square\"}]}],"
                                + "\"usage\":{\"input_tokens\":7,\"output_tokens\":3,\"total_tokens\":10}}}");
                default -> {
                    exchange.sendResponseHeaders(404, -1);
                    exchange.close();
                }
            }
        });
        server.start();
    }

    @AfterEach
    void stopServer() {
        server.stop(0);
    }

    @Test
    @SuppressWarnings("unchecked")
    void captionImageOfALocalFileIsAnsweredByTheGateway() throws IOException {
        var image = Files.write(tempDir.resolve("shot.png"), Base64.getDecoder().decode(PIXEL));
        var context = ExecutionContext.builder().sessionId("s1").build();
        context.setLlmProvider(provider());
        context.setMultiModalModel("responses/gpt-5-mini");

        var result = CaptionImageTool.builder().build()
                .execute(JsonUtil.toJson(Map.of("query", "what is this", "url", image.toString())), context);

        assertTrue(result.getResult().contains("a red square"), result.getResult());
        assertEquals(7, result.getLlmUsage().getPromptTokens());
        assertEquals(1, received.size(), "the CLI proxy must not be tried first");
        var call = received.getFirst();
        assertEquals("/api/gateway/v1/responses", call.path);
        assertEquals("Bearer user-key", call.authorization);
        var body = (Map<String, Object>) JsonUtil.fromJson(Map.class, call.body);
        assertEquals("gpt-5-mini", body.get("model"));
        assertTrue(call.body.contains("\"input_image\"") && call.body.contains("data:image/"), call.body);
    }

    @Test
    void chatStaysOnTheCliProxy() {
        var request = CompletionRequest.of(List.of(Message.of(RoleType.USER, "hi")), List.of(), null, "deepseek-v4-pro", null);

        var response = provider().completionStream(request, new DefaultStreamingCallback());

        assertEquals("chat reply", response.choices.getFirst().message.content);
        assertEquals(List.of("/api/cli/v1/chat/completions"), received.stream().map(Received::path).toList());
    }

    @Test
    void onlyTheServerProxyIsMappedToTheGateway() {
        assertEquals("https://uat.example.com/api/gateway/v1", LLMRetrySupport.responsesBase("https://uat.example.com/api/cli/v1"));
        assertEquals("https://uat.example.com/api/gateway/v1", LLMRetrySupport.responsesBase("https://uat.example.com/api/litellm/v1"));
        assertEquals("https://example.com/ai/api/gateway/v1",
                LLMRetrySupport.responsesBase("https://example.com/ai/api/cli/v1/chat/completions"));
        assertEquals("https://uat.example.com/api/gateway/v1", LLMRetrySupport.responsesBase("https://uat.example.com/api/gateway/v1"));
        assertEquals("https://litellm.example.com/v1", LLMRetrySupport.responsesBase("https://litellm.example.com/v1"));
        assertNull(LLMRetrySupport.responsesBase(null));
    }

    private LiteLLMProvider provider() {
        var url = "http://127.0.0.1:" + server.getAddress().getPort() + "/api/cli/v1";
        return new LiteLLMProvider(new LLMProviderConfig("deepseek-v4-pro", 0.7, null), url, "user-key");
    }

    private record Received(String path, String authorization, String body) {
    }
}
