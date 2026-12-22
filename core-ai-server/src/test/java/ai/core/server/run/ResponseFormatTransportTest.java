package ai.core.server.run;

import ai.core.agent.Agent;
import ai.core.agent.ExecutionContext;
import ai.core.agent.guard.GuardStatus;
import ai.core.agent.guard.RunHarnessState;
import ai.core.llm.LLMProviderConfig;
import ai.core.llm.providers.LiteLLMProvider;
import ai.core.server.domain.AgentDefinition;
import ai.core.tool.ToolCall;
import ai.core.tool.ToolCallResult;
import ai.core.utils.JsonUtil;
import com.fasterxml.jackson.databind.JsonNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * @author Lim Chen
 */
class ResponseFormatTransportTest {
    private static final String SCHEMA = "{\"type\":\"object\",\"required\":[\"n\"]}";
    private static final String OUTPUT = "{\"n\":42}";
    private static final String CONTROL = "tools and response_format are not supported together";
    private static final String CHAT_STREAM = """
        data: {"choices":[{"index":0,"delta":{"role":"assistant","content":"{\\"n\\":42}"}}]}

        data: {"choices":[{"index":0,"delta":{},"finish_reason":"stop"}]}

        data: [DONE]

        """;
    private static final String RESPONSES_STREAM = """
        data: {"type":"response.output_text.delta","delta":"{\\"n\\":42}"}

        data: {"type":"response.completed","response":{"status":"completed","output":[{"type":"message","content":[{"type":"output_text","text":"{\\"n\\":42}"}]}]}}

        data: [DONE]

        """;

    private static ToolCall lookup() {
        return new ToolCall("lookup", "Lookup", List.of()) {
            @Override
            public ToolCallResult execute(String arguments) {
                return ToolCallResult.completed("ok");
            }
        };
    }

    @Test
    void chatCombinationErrorsUseThePromptWithoutResendingTheRejectedFormat() throws IOException {
        verifyEndpoint(false, "response_format cannot be combined with tools");
    }

    @Test
    void responsesTextFormatErrorsUseThePromptWithoutResendingTheRejectedFormat() throws IOException {
        verifyEndpoint(true, "tools and text.format are not supported together");
    }

    private void verifyEndpoint(boolean responses, String reason) throws IOException {
        for (int status : List.of(400, 422)) {
            new Trial(responses, status, reason).run();
            new Trial(responses, status, CONTROL).run();
        }
    }

    private static final class Trial {
        private final boolean responses;
        private final int status;
        private final String reason;
        private final String format;
        private final List<JsonNode> requests = new CopyOnWriteArrayList<>();

        Trial(boolean responses, int status, String reason) {
            this.responses = responses;
            this.status = status;
            this.reason = reason;
            format = responses ? "/text/format" : "/response_format/json_schema";
        }

        void run() throws IOException {
            var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext(responses ? "/v1/responses" : "/v1/chat/completions", this::respond);
            server.start();
            try {
                var model = responses ? "responses/example" : "example";
                var url = "http://127.0.0.1:" + server.getAddress().getPort() + "/v1";
                var provider = new LiteLLMProvider(new LLMProviderConfig(model, 0.0, null), url, "test");
                var definition = new AgentDefinition();
                definition.responseSchema = SCHEMA;
                definition.responseSchemaStrict = Boolean.TRUE;
                var context = ExecutionContext.empty();
                var builder = Agent.builder().model(model).llmProvider(provider).toolCalls(List.of(lookup())).compression(false);
                AgentHarnessAssembler.apply(builder, definition, context, null);
                assertEquals(OUTPUT, builder.build().run("Read the count", context));
                assertEquals(2, requests.size());
                assertTrue(requests.getFirst().at(format).get("strict").asBoolean());
                assertTrue(requests.getLast().at(format).isMissingNode());
                assertTrue(requests.stream().allMatch(request -> request.path("tools").size() == 1));
                assertTrue(requests.getLast().at(responses ? "/instructions" : "/messages/0/content/0/text").asText().contains(SCHEMA));
                var verdict = RunHarnessState.of(context).terminalOutcome(true);
                assertTrue(verdict.schemaValid());
                assertTrue(verdict.nativeResponseFormatDegraded());
                assertEquals(GuardStatus.SATISFIED, verdict.status());
            } finally {
                server.stop(0);
            }
        }

        private void respond(HttpExchange exchange) throws IOException {
            try (exchange) {
                var request = JsonUtil.OBJECT_MAPPER.readTree(exchange.getRequestBody());
                requests.add(request);
                boolean reject = !request.at(format).isMissingNode();
                var error = JsonUtil.toJson(Map.of("error", Map.of("message", reason, "type", "invalid_request_error")));
                var result = reject ? error : responses ? RESPONSES_STREAM : CHAT_STREAM;
                exchange.getResponseHeaders().set("Content-Type", reject ? "application/json" : "text/event-stream");
                exchange.sendResponseHeaders(reject ? status : 200, 0);
                exchange.getResponseBody().write(result.getBytes(StandardCharsets.UTF_8));
            }
        }
    }
}
