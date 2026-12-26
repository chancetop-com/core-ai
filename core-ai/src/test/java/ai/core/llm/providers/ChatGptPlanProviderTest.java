package ai.core.llm.providers;

import ai.core.agent.CancellationException;
import ai.core.api.jsonschema.JsonSchema;
import ai.core.llm.LLMProviderConfig;
import ai.core.llm.domain.CompletionRequest;
import ai.core.llm.domain.CompletionResponse;
import ai.core.llm.domain.Content;
import ai.core.llm.domain.FinishReason;
import ai.core.llm.domain.Function;
import ai.core.llm.domain.Message;
import ai.core.llm.domain.ReasoningEffort;
import ai.core.llm.domain.RoleType;
import ai.core.llm.domain.Tool;
import ai.core.llm.domain.ToolType;
import ai.core.llm.streaming.DefaultStreamingCallback;
import ai.core.utils.JsonUtil;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ChatGptPlanProviderTest {
    private static final String TOOL_REPLY = """
            {"type":"response.created","response":{"id":"resp_1"}}
            {"type":"response.reasoning_summary_part.added","output_index":0}
            {"type":"response.reasoning_summary_text.delta","output_index":0,"delta":"**Look**"}
            {"type":"response.reasoning_summary_part.added","output_index":0}
            {"type":"response.reasoning_summary_text.delta","output_index":0,"delta":"**Decide**"}
            {"type":"response.output_item.done","output_index":0,"item":{"type":"reasoning","id":"rs_1","encrypted_content":"secret","summary":[{"type":"summary_text","text":"**Look**"},{"type":"summary_text","text":"**Decide**"}]}}
            {"type":"response.output_text.delta","output_index":1,"delta":"Checking."}
            {"type":"response.output_item.added","output_index":2,"item":{"type":"function_call","id":"fc_1","call_id":"call_1","name":"lookup","namespace":"core_ai","arguments":""}}
            {"type":"response.function_call_arguments.done","output_index":2,"item_id":"fc_1","arguments":"{\\"q\\":1}"}
            {"type":"response.completed","response":{"id":"resp_1","status":"completed","usage":{"input_tokens":10,"output_tokens":5,"total_tokens":15,"input_tokens_details":{"cached_tokens":4}}}}
            """;
    private static final String TEXT_REPLY = """
            {"type":"response.output_text.delta","output_index":0,"delta":"Done"}
            {"type":"response.completed","response":{"id":"resp_2","status":"completed"}}
            """;

    private final Deque<Answer> answers = new ArrayDeque<>();
    private final List<Map<String, Object>> bodies = new ArrayList<>();
    private final List<String> authorizations = new ArrayList<>();
    private final Tokens tokens = new Tokens();
    private HttpServer server;
    private ChatGptPlanProvider provider;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/v1/responses", exchange -> {
            bodies.add(JsonUtil.fromJson(Map.class, new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8)));
            authorizations.add(exchange.getRequestHeaders().getFirst("Authorization"));
            var answer = answers.remove();
            var body = answer.body.getBytes(StandardCharsets.UTF_8);
            // like api.openai.com, which streams the answer of a plan request without naming its content type
            if (answer.status != 200) exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(answer.status, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        var config = new LLMProviderConfig("gpt-6.1-sol", null, null);
        config.setReasoningEffort("medium");
        provider = new ChatGptPlanProvider(config, "http://127.0.0.1:" + server.getAddress().getPort() + "/v1", tokens);
    }

    @AfterEach
    void stopServer() {
        server.stop(0);
    }

    @Test
    @SuppressWarnings("unchecked")
    void sendsOnlyWhatAPlanAccepts() {
        answers.add(events(TEXT_REPLY));
        var request = request(Message.of(RoleType.SYSTEM, "Be brief."), Message.of(RoleType.USER, "Hi"));
        request.topP = 0.5;
        request.maxCompletionTokens = 100;
        request.setSessionId("session-1");

        var response = complete(request);

        assertEquals("Done", response.choices.getFirst().message.content);
        var body = bodies.getFirst();
        for (var field : List.of("temperature", "top_p", "max_output_tokens")) assertFalse(body.containsKey(field), field);
        assertEquals(Boolean.FALSE, body.get("store"));
        assertEquals(Boolean.TRUE, body.get("stream"));
        assertEquals("Be brief.", body.get("instructions"));
        assertEquals("session-1", body.get("prompt_cache_key"));
        assertEquals(Map.of("effort", "medium", "summary", "auto"), body.get("reasoning"));
        var namespace = ((List<Map<String, Object>>) body.get("tools")).getFirst();
        assertEquals("namespace", namespace.get("type"));
        assertEquals("lookup", ((List<Map<String, Object>>) namespace.get("tools")).getFirst().get("name"));
        assertEquals("Bearer token-1", authorizations.getFirst());
    }

    @Test
    void theRequestedThinkingLevelWinsOverTheConnection() {
        answers.add(events(TEXT_REPLY));
        var request = request(Message.of(RoleType.USER, "Hi"));
        request.reasoningEffort = ReasoningEffort.LOW;
        complete(request);
        assertEquals("low", ((Map<?, ?>) bodies.getFirst().get("reasoning")).get("effort"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void returnsTheReasoningBehindAToolCallWithItsResult() {
        answers.add(events(TOOL_REPLY));
        answers.add(events(TEXT_REPLY));
        answers.add(events(TEXT_REPLY));
        var first = complete(request(Message.of(RoleType.USER, "Hi")));
        var reply = first.choices.getFirst().message;
        assertEquals(FinishReason.TOOL_CALLS, first.choices.getFirst().finishReason);
        assertEquals("**Look**\n\n**Decide**", reply.reasoningContent);
        assertEquals("lookup", reply.toolCalls.getFirst().function.name);
        assertEquals(4, first.usage.getPromptTokensDetails().cachedTokens);

        var history = new Message[]{Message.of(RoleType.USER, "Hi"), assistant(reply), Message.of(RoleType.TOOL, "42", null, "call_1", null)};
        complete(request(history));
        var input = (List<Map<String, Object>>) bodies.get(1).get("input");
        assertEquals(List.of("message", "reasoning", "message", "function_call", "function_call_output"), input.stream().map(item -> item.get("type")).toList());
        assertEquals("secret", input.get(1).get("encrypted_content"));
        assertEquals("core_ai", input.get(3).get("namespace"));

        var otherModel = request(history);
        otherModel.model = "gpt-6-luna";
        complete(otherModel);
        var otherInput = (List<Map<String, Object>>) bodies.get(2).get("input");
        assertTrue(otherInput.stream().noneMatch(item -> "reasoning".equals(item.get("type"))), "another model cannot read it");
    }

    @Test
    @SuppressWarnings("unchecked")
    void dropsReasoningTheEndpointNoLongerAccepts() {
        answers.add(events(TOOL_REPLY));
        answers.add(new Answer(400, "{\"error\":{\"code\":\"invalid_encrypted_content\",\"message\":\"could not be verified\"}}"));
        answers.add(events(TEXT_REPLY));
        var reply = complete(request(Message.of(RoleType.USER, "Hi"))).choices.getFirst().message;
        complete(request(Message.of(RoleType.USER, "Hi"), assistant(reply), Message.of(RoleType.TOOL, "42", null, "call_1", null)));
        var input = (List<Map<String, Object>>) bodies.get(2).get("input");
        assertTrue(input.stream().noneMatch(item -> "reasoning".equals(item.get("type"))));
    }

    @Test
    void renewsARefusedTokenOnce() {
        answers.add(new Answer(401, "{\"detail\":\"expired\"}"));
        answers.add(events(TEXT_REPLY));
        complete(request(Message.of(RoleType.USER, "Hi")));
        assertEquals(List.of("Bearer token-1", "Bearer token-2"), authorizations);

        answers.add(new Answer(401, "{\"detail\":\"no\"}"));
        answers.add(new Answer(401, "{\"detail\":\"still no\"}"));
        var error = assertThrows(LLMStreamException.class, () -> complete(request(Message.of(RoleType.USER, "Hi"))));
        assertTrue(error.getMessage().contains("Sign in again"), error.getMessage());
        assertTrue(answers.isEmpty());
    }

    @Test
    void explainsAReachedLimitWithoutRetrying() {
        answers.add(new Answer(429, "{\"error\":{\"code\":\"subscription_sharing_usage_limit_exceeded\",\"message\":\"limit\"}}"));
        var error = assertThrows(LLMStreamException.class, () -> complete(request(Message.of(RoleType.USER, "Hi"))));
        assertEquals("subscription_sharing_usage_limit_exceeded", error.code());
        assertTrue(error.getMessage().contains(ChatGptPlanFailure.USAGE_URL));

        answers.add(events("{\"type\":\"response.failed\",\"response\":{\"error\":{\"code\":\"subscription_sharing_usage_limit_exceeded\",\"message\":\"limit\"}}}"));
        var streamed = assertThrows(LLMStreamException.class, () -> complete(request(Message.of(RoleType.USER, "Hi"))));
        assertTrue(streamed.getMessage().contains(ChatGptPlanFailure.USAGE_URL), "the same refusal can arrive inside the stream");
        assertEquals(2, bodies.size());
    }

    @Test
    void reportsAnOversizedPromptSoTheAgentCanCompress() {
        answers.add(new Answer(400, "{\"error\":{\"code\":\"context_length_exceeded\",\"message\":\"Your input exceeds the context window of this model.\"}}"));
        assertThrows(LLMContextWindowExceededException.class, () -> complete(request(Message.of(RoleType.USER, "Hi"))));
    }

    @Test
    void triesAgainWithoutImagesWhenTheRequestIsTooLarge() {
        answers.add(new Answer(413, "{\"detail\":\"too big\"}"));
        answers.add(events(TEXT_REPLY));
        var message = Message.of(RoleType.USER, "Hi");
        message.content = List.of(Content.of("Hi"), Content.of(Content.ImageUrl.of("data:image/png;base64,iVBORw0KGgo=", null)));

        assertEquals("Done", complete(request(message)).choices.getFirst().message.content);
        assertEquals(2, bodies.size());
        assertTrue(JsonUtil.toJson(bodies.getFirst()).contains("iVBORw0KGgo"));
        assertFalse(JsonUtil.toJson(bodies.getLast()).contains("iVBORw0KGgo"));
    }

    @Test
    void doesNotPassOffACutConnectionAsAnAnswer() {
        answers.add(events("{\"type\":\"response.output_text.delta\",\"output_index\":0,\"delta\":\"Half\"}"));
        var error = assertThrows(RuntimeException.class, () -> complete(request(Message.of(RoleType.USER, "Hi"))));
        assertTrue(error.getMessage().contains("after partial output"), error.getMessage());
        assertEquals(1, bodies.size(), "text that was already shown must not be produced twice");
    }

    @Test
    void stopsWhenTheUserCancels() {
        var callback = new DefaultStreamingCallback() {
            @Override
            public boolean isCancelled() {
                return true;
            }
        };
        assertThrows(CancellationException.class, () -> provider.completionStream(request(Message.of(RoleType.USER, "Hi")), callback));
        assertTrue(bodies.isEmpty());
    }

    @Test
    void sendsTheTokenNowhereElse() {
        assertTrue(ChatGptPlanProvider.trustedEndpoint("https://api.openai.com/v1", "api.openai.com"));
        for (var url : List.of("http://api.openai.com/v1", "https://api.openai.com.evil.test/v1", "https://evil.test/api.openai.com", "https://user@evil.test/v1", "not a url")) {
            assertFalse(ChatGptPlanProvider.trustedEndpoint(url, "api.openai.com"), url);
        }
        assertInstanceOf(IllegalArgumentException.class,
                assertThrows(RuntimeException.class, () -> new ChatGptPlanProvider(new LLMProviderConfig("m", null, null), "https://evil.test/v1", tokens)));
    }

    @Test
    void readsBothShapesOfARefusal() {
        var bare = ChatGptPlanFailure.of(new core.framework.http.HTTPClientException("invalid sse response, statusCode=403, content-type=application/json, body={\"detail\":\"region\"}", "X"));
        assertEquals(403, bare.status());
        assertEquals("region", bare.detail());
        assertNull(bare.code());
        assertTrue(new ChatGptPlanFailure(503, "subscription_sharing_usage_unavailable", null).temporary());
        assertFalse(new ChatGptPlanFailure(403, "subscription_sharing_user_not_eligible", null).temporary());
    }

    private CompletionResponse complete(CompletionRequest request) {
        return provider.completionStream(request, new DefaultStreamingCallback());
    }

    private CompletionRequest request(Message... messages) {
        var function = new Function();
        function.name = "lookup";
        function.description = "Look something up";
        function.parameters = new JsonSchema();
        function.parameters.type = JsonSchema.PropertyType.OBJECT;
        var tool = new Tool();
        tool.type = ToolType.FUNCTION;
        tool.function = function;
        return CompletionRequest.of(List.of(messages), List.of(tool), 0.7, "gpt-6.1-sol", "test");
    }

    private Message assistant(ai.core.llm.domain.AssistantMessage reply) {
        var message = new Message();
        message.role = RoleType.ASSISTANT;
        message.content = List.of(Content.of(reply.content));
        message.toolCalls = reply.toolCalls;
        return message;
    }

    private Answer events(String lines) {
        var stream = new StringBuilder();
        for (var line : lines.strip().split("\n")) stream.append("data: ").append(line.strip()).append("\n\n");
        return new Answer(200, stream.toString());
    }

    private record Answer(int status, String body) {
    }

    private static final class Tokens implements AccessTokenSource {
        private int number = 1;

        @Override
        public String current() {
            return "token-" + number;
        }

        @Override
        public String replace(String refused) {
            number++;
            return current();
        }
    }
}
