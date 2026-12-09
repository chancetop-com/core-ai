package ai.core.decision;

import ai.core.utils.JsonUtil;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * @author stephen
 */
class CoreAiGatewayDecisionProviderTest {
    private final AtomicInteger statusCode = new AtomicInteger(400);
    private final AtomicBoolean catalogHasModels = new AtomicBoolean(false);
    private final AtomicReference<String> lastRequest = new AtomicReference<>();
    private final AtomicReference<String> successPayload = new AtomicReference<>(
            "{\"model\":\"decision-1\",\"answers\":{\"q\":{\"type\":\"noul\",\"noul\":0.5}}}");
    private HttpServer server;

    @BeforeEach
    void setUp() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/decisions", exchange -> {
            lastRequest.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            int code = statusCode.get();
            var payload = code == 200
                    ? successPayload.get()
                    : "{\"message\":\"no enabled gateway model configured for endpoint: decision\"}";
            var bytes = payload.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(code, bytes.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(bytes);
            }
        });
        server.start();
    }

    @AfterEach
    void tearDown() {
        server.stop(0);
    }

    @Test
    void backsOffAvailabilityWhenGatewayHasNoDecisionModelsAndRecoversWhenCatalogLoads() {
        var baseUrl = "http://" + InetAddress.getLoopbackAddress().getHostName() + ":" + server.getAddress().getPort();
        var provider = new CoreAiGatewayDecisionProvider(baseUrl, "hub-token", catalogHasModels::get);
        var sessionScoped = provider.withSessionId("s-1");
        assertTrue(sessionScoped.isAvailable());

        var request = new DecisionRequest(null, "ping", List.of(DecisionQuestion.noul("q", "?", null)));
        assertThrows(DecisionException.class, () -> sessionScoped.decide(request));

        assertFalse(provider.isAvailable());
        assertFalse(sessionScoped.isAvailable());

        catalogHasModels.set(true);
        assertTrue(sessionScoped.isAvailable());
    }

    @Test
    @SuppressWarnings("unchecked")
    void forwardsMultimodalInputBlocksWithoutStateAndParsesModalityUsage() {
        statusCode.set(200);
        successPayload.set("""
                {"model":"gemini-decision-1",
                 "answers":{"q":{"type":"noul","noul":0.91}},
                 "usage":{"input_tokens":1600,"output_tokens":0,
                          "input_tokens_by_modality":{"text":100,"image":1200,"audio":300}}}""");
        var baseUrl = "http://" + InetAddress.getLoopbackAddress().getHostName() + ":" + server.getAddress().getPort();
        var provider = new CoreAiGatewayDecisionProvider(baseUrl, "hub-token");
        var request = DecisionRequest.ofInputs("gemini-decision-1", List.of(
                new DecisionInputBlock.Text("check clip"),
                new DecisionInputBlock.Video("https://cdn.example.com/a.mp4", null, "video/mp4", "low", null)),
                List.of(DecisionQuestion.noul("q", "Damaged?", null)));

        var response = provider.decide(request);

        var body = (Map<String, Object>) JsonUtil.fromJson(Map.class, lastRequest.get());
        assertFalse(body.containsKey("state"), "gateway wire body must not include state for input-only requests");
        assertTrue(body.get("input") instanceof List);
        var input = (List<Map<String, Object>>) body.get("input");
        assertEquals(2, input.size());
        assertEquals("video", input.get(1).get("type"));
        assertEquals("https://cdn.example.com/a.mp4", input.get(1).get("uri"));
        assertEquals(Map.of("text", 100, "image", 1200, "audio", 300), response.usage().inputTokensByModality());
    }
}
