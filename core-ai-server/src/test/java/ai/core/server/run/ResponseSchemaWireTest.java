package ai.core.server.run;

import ai.core.agent.Agent;
import ai.core.agent.ExecutionContext;
import ai.core.agent.guard.GuardStatus;
import ai.core.agent.guard.RunHarnessState;
import ai.core.llm.LLMProviderConfig;
import ai.core.llm.providers.LiteLLMProvider;
import ai.core.server.domain.AgentDefinition;
import ai.core.utils.JsonUtil;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectReader;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * @author Lim Chen
 */
class ResponseSchemaWireTest {
    private static final ObjectReader EXACT = JsonUtil.OBJECT_MAPPER.reader().with(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS);

    private static void respond(HttpExchange exchange, List<JsonNode> requests) throws IOException {
        try (exchange) {
            var body = EXACT.readTree(exchange.getRequestBody());
            requests.add(body);
            var allowed = body.at("/response_format/json_schema/schema/properties/n/enum/0");
            var answer = JsonUtil.toJson("{\"n\":" + allowed + "}");
            var stream = """
                data: {"choices":[{"index":0,"delta":{"role":"assistant","content":$answer}}]}

                data: {"choices":[{"index":0,"delta":{},"finish_reason":"stop"}]}

                data: [DONE]

                """.replace("$answer", answer);
            exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
            exchange.sendResponseHeaders(200, 0);
            exchange.getResponseBody().write(stream.getBytes(StandardCharsets.UTF_8));
        }
    }

    @Test
    void providerCanReturnItsOnlyAllowedValueOnTheFirstAttempt() throws IOException {
        var requests = new CopyOnWriteArrayList<JsonNode>();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", exchange -> respond(exchange, requests));
        server.start();
        try {
            var url = "http://127.0.0.1:" + server.getAddress().getPort() + "/v1";
            var provider = new LiteLLMProvider(new LLMProviderConfig("test", 0.0, null), url, "test");
            for (var value : List.of("0.10000000000000000001", "12.34567890123456789", "9007199254740993", "0.125")) {
                requests.clear();
                verifyRoundTrip(provider, requests, value);
            }
        } finally {
            server.stop(0);
        }
    }

    private void verifyRoundTrip(LiteLLMProvider provider, List<JsonNode> requests, String value) throws IOException {
        var definition = new AgentDefinition();
        definition.responseSchemaStrict = Boolean.TRUE;
        definition.responseSchema = """
            {"type":"object","required":["n"],"additionalProperties":false,
             "properties":{"n":{"type":"number","minimum":$value,"maximum":$value,"enum":[$value]}},
             "examples":[{"label":null}]}
            """.replace("$value", value);
        var context = ExecutionContext.empty();
        var builder = Agent.builder().llmProvider(provider).model("test").compression(false);
        AgentHarnessAssembler.apply(builder, definition, context, null);
        var actual = builder.build().run("Return the only allowed number", context);
        assertEquals(1, requests.size());
        var format = requests.getFirst().at("/response_format/json_schema");
        assertTrue(format.path("strict").asBoolean());
        assertEquals(EXACT.readTree(definition.responseSchema), format.get("schema"));
        assertEquals("{\"n\":" + value + "}", actual);
        var verdict = RunHarnessState.of(context).terminalOutcome(true);
        assertEquals(GuardStatus.SATISFIED, verdict.status());
        assertTrue(verdict.schemaValid());
    }
}
