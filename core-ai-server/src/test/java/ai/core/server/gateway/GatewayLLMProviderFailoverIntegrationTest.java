package ai.core.server.gateway;

import ai.core.api.server.gateway.GatewayRoutingConstants;
import ai.core.llm.LLMProviderConfig;
import ai.core.llm.domain.CompletionRequest;
import ai.core.llm.domain.Message;
import ai.core.llm.domain.RoleType;
import ai.core.llm.streaming.DefaultStreamingCallback;
import ai.core.server.domain.GatewayModelConfig;
import ai.core.server.domain.GatewayProviderConfig;
import ai.core.server.domain.GatewayRoutingPolicyConfig;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Exercises the failover path through the real HTTP/SSE transport instead of a stubbed upstream:
 * a provider reporting an in-stream error must hand the request to the next model in the chain.
 */
class GatewayLLMProviderFailoverIntegrationTest {

    private HttpServer failingServer;
    private HttpServer healthyServer;

    @AfterEach
    void stopServers() {
        if (failingServer != null) failingServer.stop(0);
        if (healthyServer != null) healthyServer.stop(0);
    }

    @Test
    void switchesToFallbackModelWhenUpstreamStreamReportsAnError() throws IOException {
        var failingCalls = new int[1];
        failingServer = server(exchange -> {
            failingCalls[0]++;
            respond(exchange, """
                    data: {"error":{"message":"upstream overloaded, retry later"}}

                    data: [DONE]

                    """);
        });
        var healthyCalls = new int[1];
        healthyServer = server(exchange -> {
            healthyCalls[0]++;
            respond(exchange, """
                    data: {"choices":[{"delta":{"role":"assistant"},"index":0}]}

                    data: {"choices":[{"delta":{"content":"served by fallback"},"index":0}]}

                    data: [DONE]

                    """);
        });

        var primaryProvider = provider("deepseek", "http://127.0.0.1:" + failingServer.getAddress().getPort() + "/v1");
        var backupProvider = provider("azure", "http://127.0.0.1:" + healthyServer.getAddress().getPort() + "/v1");
        var primaryModel = model("deepseek-v4", primaryProvider.id);
        primaryModel.fallbackModelIds = List.of("gpt-6");
        var gateway = gateway(List.of(primaryProvider, backupProvider), List.of(primaryModel, model("gpt-6", backupProvider.id)));

        var response = gateway.completion(request("deepseek-v4"));

        assertEquals("served by fallback", response.choices.getFirst().message.content);
        assertEquals(1, failingCalls[0]);
        assertEquals(1, healthyCalls[0]);
    }

    @Test
    void doesNotSwitchWhenUpstreamRejectsTheRequest() throws IOException {
        var failingCalls = new int[1];
        failingServer = server(exchange -> {
            failingCalls[0]++;
            respond(exchange, """
                    data: {"error":{"message":"invalid request: context length exceeded"}}

                    data: [DONE]

                    """);
        });
        var healthyCalls = new int[1];
        healthyServer = server(exchange -> {
            healthyCalls[0]++;
            respond(exchange, "data: [DONE]\n\n");
        });

        var primaryProvider = provider("deepseek", "http://127.0.0.1:" + failingServer.getAddress().getPort() + "/v1");
        var backupProvider = provider("azure", "http://127.0.0.1:" + healthyServer.getAddress().getPort() + "/v1");
        var primaryModel = model("deepseek-v4", primaryProvider.id);
        primaryModel.fallbackModelIds = List.of("gpt-6");
        var gateway = gateway(List.of(primaryProvider, backupProvider), List.of(primaryModel, model("gpt-6", backupProvider.id)));

        assertThrows(RuntimeException.class, () -> gateway.completion(request("deepseek-v4")));
        assertEquals(1, failingCalls[0]);
        assertEquals(0, healthyCalls[0]);
    }

    @Test
    void agentRetriesModelNotOpenUsingTheNextProvidersUpstreamModelOverHttp() throws IOException {
        var calls = new CopyOnWriteArrayList<String>();
        failingServer = server(exchange -> {
            calls.add(GatewayJson.MAPPER.readTree(exchange.getRequestBody()).path("model").textValue());
            var bytes = """
                    {"error":{"code":"ModelNotOpen","message":"Model is not activated","type":"Not Found"}}
                    """.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json; charset=utf-8");
            exchange.sendResponseHeaders(404, bytes.length);
            try (var output = exchange.getResponseBody()) {
                output.write(bytes);
            }
        });
        healthyServer = server(exchange -> {
            calls.add(GatewayJson.MAPPER.readTree(exchange.getRequestBody()).path("model").textValue());
            respond(exchange, """
                    data: {"choices":[{"delta":{"role":"assistant","content":"hello"},"index":0}]}

                    data: [DONE]

                    """);
        });
        var first = provider("first", "http://127.0.0.1:" + failingServer.getAddress().getPort() + "/v1");
        var second = provider("second", "http://127.0.0.1:" + healthyServer.getAddress().getPort() + "/v1");
        first.pool = GatewayRoutingConstants.POOL_CODING;
        second.pool = GatewayRoutingConstants.POOL_CODING;
        var primary = model("deepseek-flash", first.id);
        primary.id = "row-1";
        primary.upstreamModel = "flash-a";
        var backup = model("deepseek-flash", second.id);
        backup.id = "row-2";
        backup.upstreamModel = "flash-b";
        var policy = GatewayRoutingPolicyService.defaultPolicyConfig();
        policy.enabled = Boolean.TRUE;
        GatewayAttemptPlanner.findRule(policy, GatewayTrafficPlane.AGENT).primaryPools = List.of(GatewayRoutingConstants.POOL_CODING);
        var gateway = gateway(List.of(first, second), List.of(primary, backup), policy);
        var request = request("deepseek-flash");

        var response = gateway.completion(request);

        assertEquals("hello", response.choices.getFirst().message.content);
        assertEquals(List.of("flash-a", "flash-b"), calls);
        assertEquals("deepseek-flash", request.model);
    }

    @Test
    void externalOverflowsFromCodingQuotaErrorToOfficialOverRealHttpWhileAgentUsesOfficialDirectly() throws IOException {
        var codingCalls = new int[1];
        failingServer = server(exchange -> {
            codingCalls[0]++;
            var bytes = "{\"error\":{\"message\":\"insufficient_quota\"}}".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(402, bytes.length);
            try (var output = exchange.getResponseBody()) {
                output.write(bytes);
            }
        });
        var officialCalls = new int[1];
        healthyServer = server(exchange -> {
            officialCalls[0]++;
            respond(exchange, """
                    data: {"choices":[{"delta":{"role":"assistant"},"index":0}]}

                    data: {"choices":[{"delta":{"content":"served by official"},"index":0}]}

                    data: [DONE]

                    """);
        });

        var codingProvider = provider("neolink", "http://127.0.0.1:" + failingServer.getAddress().getPort() + "/v1");
        codingProvider.pool = GatewayRoutingConstants.POOL_CODING;
        codingProvider.modelManagementMode = GatewayRoutingConstants.MODEL_MANAGEMENT_BINDINGS;
        codingProvider.modelBindings = Map.of("claude-sonnet", "neolink-sonnet");

        var officialProvider = provider("official", "http://127.0.0.1:" + healthyServer.getAddress().getPort() + "/v1");
        officialProvider.pool = GatewayRoutingConstants.POOL_OFFICIAL;
        officialProvider.modelManagementMode = GatewayRoutingConstants.MODEL_MANAGEMENT_EXPLICIT_ROWS;

        var policy = GatewayRoutingPolicyService.defaultPolicyConfig();
        policy.enabled = Boolean.TRUE;

        var gateway = gateway(List.of(codingProvider, officialProvider), List.of(model("claude-sonnet", officialProvider.id)), policy);

        var externalResponse = gateway.completionStream(request("claude-sonnet"), new DefaultStreamingCallback(), GatewayTrafficPlane.EXTERNAL);
        assertEquals("served by official", externalResponse.choices.getFirst().message.content);
        assertEquals(1, codingCalls[0]);
        assertEquals(1, officialCalls[0]);

        var secondExternalResponse = gateway.completionStream(request("claude-sonnet"), new DefaultStreamingCallback(), GatewayTrafficPlane.EXTERNAL);
        assertEquals("served by official", secondExternalResponse.choices.getFirst().message.content);
        assertEquals(1, codingCalls[0]);
        assertEquals(2, officialCalls[0]);

        var agentResponse = gateway.completion(request("claude-sonnet"));
        assertEquals("served by official", agentResponse.choices.getFirst().message.content);
        assertEquals(1, codingCalls[0]);
        assertEquals(3, officialCalls[0]);
    }

    private HttpServer server(ExchangeHandler handler) throws IOException {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", handler::handle);
        server.start();
        return server;
    }

    private void respond(com.sun.net.httpserver.HttpExchange exchange, String body) throws IOException {
        var bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "text/event-stream; charset=utf-8");
        exchange.sendResponseHeaders(200, bytes.length);
        try (var output = exchange.getResponseBody()) {
            output.write(bytes);
        }
    }

    @SuppressWarnings("unchecked")
    private GatewayLLMProvider gateway(List<GatewayProviderConfig> providers, List<GatewayModelConfig> models) {
        return gateway(providers, models, null);
    }

    private GatewayLLMProvider gateway(List<GatewayProviderConfig> providers, List<GatewayModelConfig> models,
                                       GatewayRoutingPolicyConfig policy) {
        var routingEngine = new GatewayRoutingEngine();
        routingEngine.providerStore = GatewayStoreTestSupport.providerStore(providers);
        routingEngine.modelStore = GatewayStoreTestSupport.modelStore(models);
        if (policy != null) routingEngine.policyStore = GatewayStoreTestSupport.policyStore(policy);
        return new GatewayLLMProvider(new LLMProviderConfig(null, null, null), routingEngine, new GatewaySecretProtector("test-secret"), null);
    }

    private GatewayProviderConfig provider(String id, String baseUrl) {
        var provider = new GatewayProviderConfig();
        provider.id = id;
        provider.name = id;
        provider.type = "litellm";
        provider.baseUrl = baseUrl;
        provider.enabled = Boolean.TRUE;
        provider.updatedAt = ZonedDateTime.now();
        provider.apiKeyEncrypted = new GatewaySecretProtector("test-secret").protect("sk-test");
        return provider;
    }

    private GatewayModelConfig model(String modelId, String providerId) {
        var model = new GatewayModelConfig();
        model.id = modelId;
        model.modelId = modelId;
        model.providerId = providerId;
        model.upstreamModel = modelId;
        model.endpointTypes = List.of("chat.completions");
        model.enabled = Boolean.TRUE;
        model.priority = 100L;
        return model;
    }

    private CompletionRequest request(String model) {
        return CompletionRequest.of(List.of(Message.of(RoleType.USER, "hi")), null, null, model, null);
    }

    @FunctionalInterface
    private interface ExchangeHandler {
        void handle(com.sun.net.httpserver.HttpExchange exchange) throws IOException;
    }
}
