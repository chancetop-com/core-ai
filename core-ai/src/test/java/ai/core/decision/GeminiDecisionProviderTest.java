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
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * @author stephen
 */
class GeminiDecisionProviderTest {
    private final AtomicReference<String> lastRequest = new AtomicReference<>();
    private final AtomicReference<String> lastApiKey = new AtomicReference<>();
    private final AtomicReference<String> lastPath = new AtomicReference<>();
    private final AtomicReference<String> responseBody = new AtomicReference<>();
    private HttpServer server;
    private volatile int responseStatus = 200;

    @BeforeEach
    void setUp() throws IOException {
        responseBody.set("""
                {"answers":{
                  "is_damaged":{"type":"noul","noul":0.98,"confidence":0.98},
                  "tool_Agent":{"type":"choice","choice":"replacements",
                                "probabilities":{"replacements":0.99,"billing":0.01},"confidence":0.99},
                  "severity":{"type":"score","score":1.76,"probabilities":{"0":0.04,"1":0.16,"2":0.8},
                              "legend":{"0":"cosmetic","1":"minor","2":"major"},"confidence":0.8}},
                 "usage":{"total_tokens":246,"total_input_tokens":246,
                          "input_tokens_by_modality":[{"modality":"text","tokens":246}],"total_output_tokens":0}}
                """);
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", exchange -> {
            lastPath.set(exchange.getRequestURI().getPath());
            lastApiKey.set(exchange.getRequestHeaders().getFirst("x-goog-api-key"));
            lastRequest.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            var bytes = responseBody.get().getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(responseStatus, bytes.length);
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
    @SuppressWarnings("unchecked")
    void renamesTheRequestFieldsAndRestoresQuestionNames() {
        var provider = provider();

        var response = provider.decide(new DecisionRequest("gemini-decision-1", "{\"message\":\"cracked\"}", List.of(
                DecisionQuestion.noul("is_damaged", "Did it arrive damaged?", Map.of("true", "damaged", "false", "intact")),
                DecisionQuestion.choice("tool:Agent", "Which queue?", Map.of("billing", "Billing", "replacements", "Replacements")),
                DecisionQuestion.score("severity", "How severe?", List.of("cosmetic", "minor", "major")))));

        assertEquals("/v1beta/decisions", lastPath.get());
        assertEquals("test-key", lastApiKey.get());
        var body = body();
        assertEquals("gemini-decision-1", body.get("model"));
        assertEquals("{\"message\":\"cracked\"}", body.get("input"));
        assertFalse(body.containsKey("state"));
        var questions = (Map<String, Object>) body.get("questions");
        assertEquals(List.of("is_damaged", "tool_Agent", "severity"), List.copyOf(questions.keySet()));
        assertEquals(Map.of("true_description", "damaged", "false_description", "intact"),
                ((Map<String, Object>) questions.get("is_damaged")).get("criteria"));
        assertEquals(List.of("cosmetic", "minor", "major"), ((Map<String, Object>) questions.get("severity")).get("criteria"));

        assertEquals("gemini-decision-1", response.model());
        assertEquals(246, response.usage().inputTokens());
        assertEquals(0, response.usage().outputTokens());
        assertEquals(0.98, response.answers().get("is_damaged").probability());
        var restored = response.answers().get("tool:Agent");
        assertEquals("tool:Agent", restored.name());
        assertEquals("replacements", restored.choice());
        assertEquals(1.76, response.answers().get("severity").score());
        assertEquals("major", response.answers().get("severity").legend().get("2"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void mapsYesNoCriteriaOntoTheNamesGoogleAccepts() {
        var provider = provider();

        provider.decide(new DecisionRequest("gemini-decision-1", "ping", List.of(
                DecisionQuestion.noul("q", "Is this a test?", Map.of("yes", "it is", "no", "it is not")))));

        var question = (Map<String, Object>) ((Map<String, Object>) body().get("questions")).get("q");
        assertEquals(Map.of("true_description", "it is", "false_description", "it is not"), question.get("criteria"));
        assertEquals("Is this a test?", question.get("instructions"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void dropsNoulCriteriaGoogleCannotName() {
        var provider = provider();

        provider.decide(new DecisionRequest("gemini-decision-1", "ping", List.of(
                DecisionQuestion.noul("q", "Is this a test?", Map.of("maybe", "it depends")))));

        var question = (Map<String, Object>) ((Map<String, Object>) body().get("questions")).get("q");
        assertNull(question.get("criteria"));
        assertEquals("Is this a test?", question.get("instructions"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void keepsDistinctIdsWhenSanitizingCollides() {
        responseBody.set("""
                {"answers":{"tool_Agent":{"type":"noul","noul":0.5},"tool_Agent_2":{"type":"noul","noul":0.6}}}
                """);
        var provider = provider();

        var response = provider.decide(new DecisionRequest("gemini-decision-1", "ping", List.of(
                DecisionQuestion.noul("tool:Agent", "First?", null),
                DecisionQuestion.noul("tool/Agent", "Second?", null))));

        var questions = (Map<String, Object>) body().get("questions");
        assertEquals(List.of("tool_Agent", "tool_Agent_2"), List.copyOf(questions.keySet()));
        assertEquals(0.5, response.answers().get("tool:Agent").probability());
        assertEquals(0.6, response.answers().get("tool/Agent").probability());
    }

    @Test
    void rejectsDuplicateQuestionNames() {
        var provider = provider();

        assertThrows(IllegalArgumentException.class, () -> provider.decide(new DecisionRequest("gemini-decision-1", "ping",
                List.of(DecisionQuestion.noul("q", "One?", null), DecisionQuestion.noul("q", "Two?", null)))));
    }

    @Test
    @SuppressWarnings("unchecked")
    void sendsMultimodalContentBlocksAndParsesUsageByModality() {
        responseBody.set("""
                {"answers":{"shows_damage":{"type":"noul","noul":0.95}},
                 "usage":{"total_tokens":1824,"total_input_tokens":1824,"total_output_tokens":0,
                          "input_tokens_by_modality":[
                            {"modality":"text","tokens":64},
                            {"modality":"image","tokens":1500},
                            {"modality":"audio","tokens":260}]}}
                """);
        var provider = provider();
        var blocks = List.<DecisionInputBlock>of(
                new DecisionInputBlock.Text("Claim context"),
                new DecisionInputBlock.Image("https://cdn.example.com/p.jpg", null, "image/jpeg", "ultra_high"),
                new DecisionInputBlock.Audio("https://cdn.example.com/a.mp3", null, "audio/mp3",
                        new DecisionInputBlock.MediaProcessing("static", "1s", "10s", null, null)),
                new DecisionInputBlock.Video("https://cdn.example.com/v.mov", null, "video/quicktime", "high",
                        new DecisionInputBlock.MediaProcessing("static", "5s", "45s", 1.0, List.of("frames", "audio"))),
                new DecisionInputBlock.Document("https://cdn.example.com/d.pdf", null, "application/pdf",
                        new DecisionInputBlock.DocumentProcessing(List.of("page_image"))));

        var response = provider.decide(DecisionRequest.ofInputs("gemini-decision-1", blocks, List.of(
                DecisionQuestion.noul("shows_damage", "Is there damage?", null))));

        var body = body();
        assertFalse(body.containsKey("state"));
        var input = (List<Map<String, Object>>) body.get("input");
        assertEquals(5, input.size());
        assertEquals("text", input.get(0).get("type"));
        assertEquals("image", input.get(1).get("type"));
        assertEquals("audio", input.get(2).get("type"));
        assertEquals("ultra_high", input.get(1).get("resolution"));
        var videoWire = input.get(3);
        assertEquals("video", videoWire.get("type"));
        assertEquals("video/quicktime", videoWire.get("mime_type"));
        assertEquals("high", videoWire.get("resolution"));
        assertFalse(videoWire.containsKey("name"));
        var proc = (Map<String, Object>) videoWire.get("processing");
        assertEquals("static", proc.get("type"));
        assertEquals("5s", proc.get("start_offset"));
        assertEquals("45s", proc.get("end_offset"));
        assertEquals(1.0, ((Number) proc.get("fps")).doubleValue(), 1e-9);
        assertEquals(List.of("frames", "audio"), proc.get("content_layers"));
        assertEquals("document", input.get(4).get("type"));

        assertEquals(1824, response.usage().inputTokens());
        assertEquals(0, response.usage().outputTokens());
        assertEquals(Map.of("text", 64, "image", 1500, "audio", 260), response.usage().inputTokensByModality());
    }

    @Test
    void keepsVendorStatusCodeAndErrorCode() {
        responseStatus = 400;
        responseBody.set("{\"error\":{\"code\":\"invalid_request\",\"message\":\"Unknown parameter 'state'.\"}}");
        var provider = provider();

        var error = assertThrows(DecisionException.class, () -> provider.decide(new DecisionRequest("gemini-decision-1", "ping",
                List.of(DecisionQuestion.noul("q", "Is this a test?", null)))));

        assertEquals(400, error.statusCode());
        assertEquals("invalid_request", error.code());
        assertTrue(error.getMessage().contains("Unknown parameter 'state'."));
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> body() {
        return (Map<String, Object>) JsonUtil.fromJson(Map.class, lastRequest.get());
    }

    private GeminiDecisionProvider provider() {
        return new GeminiDecisionProvider(baseUrl(), "test-key", "/v1beta/decisions");
    }

    private String baseUrl() {
        return "http://" + InetAddress.getLoopbackAddress().getHostName() + ":" + server.getAddress().getPort();
    }
}
