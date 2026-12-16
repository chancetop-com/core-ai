package ai.core.server.gateway;

import ai.core.api.server.gateway.GatewayRoutingConstants;
import ai.core.llm.LLMProviderConfig;
import ai.core.llm.ModalitySupport;
import ai.core.llm.domain.Choice;
import ai.core.llm.domain.CompletionRequest;
import ai.core.llm.domain.CompletionResponse;
import ai.core.llm.domain.FinishReason;
import ai.core.llm.domain.Message;
import ai.core.llm.domain.RoleType;
import ai.core.llm.domain.Usage;
import ai.core.llm.providers.LiteLLMProvider;
import ai.core.llm.streaming.DefaultStreamingCallback;
import ai.core.llm.streaming.StreamingCallback;
import ai.core.server.domain.GatewayModelConfig;
import ai.core.server.domain.GatewayOverflowCircuitBreakerConfig;
import ai.core.server.domain.GatewayPlaneRule;
import ai.core.server.domain.GatewayProviderConfig;
import ai.core.server.domain.GatewayRoutingPolicyConfig;
import ai.core.sse.RawSseChannel;
import com.fasterxml.jackson.databind.ObjectMapper;
import core.framework.api.http.HTTPStatus;
import core.framework.http.EventSource;
import core.framework.http.HTTPClientException;
import core.framework.http.HTTPRequest;
import core.framework.http.HTTPResponse;
import core.framework.internal.web.response.ResponseImpl;
import core.framework.web.Response;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.ZonedDateTime;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Queue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@SuppressFBWarnings("RFI_SET_ACCESSIBLE")
class GatewayProxyTrafficRoutingTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String MODEL_NOT_OPEN = "{\"error\":{\"code\":\"ModelNotOpen\"}}";

    private static byte[] json(Object value) {
        try {
            return MAPPER.writeValueAsBytes(value);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    @Test
    void policyOffKeepsLegacyRouteWithoutCooldownOrBreakerEffects() {
        var coding = pooledProvider("coding-1", "openai", "https://coding.example.com/v1",
                GatewayRoutingConstants.POOL_CODING, GatewayRoutingConstants.MODEL_MANAGEMENT_EXPLICIT_ROWS, null);
        var official = pooledProvider("official-1", "openai", "https://official.example.com/v1",
                GatewayRoutingConstants.POOL_OFFICIAL, GatewayRoutingConstants.MODEL_MANAGEMENT_EXPLICIT_ROWS, null);
        var codingModel = model("claude-sonnet", coding.id, "coding-sonnet", List.of("chat.completions"), 10L);
        var officialModel = model("claude-sonnet", official.id, "official-sonnet", List.of("chat.completions"), 20L);
        var disabledPolicy = policy(false, true, GatewayRoutingConstants.OVERFLOW_TRIGGER_QUOTA_ONLY,
                GatewayRoutingConstants.MISSING_MODEL_ALLOW_OFFICIAL_DIRECT, 3, 2);

        var service = scriptedService(List.of(coding, official), List.of(codingModel, officialModel), disabledPolicy);
        service.enqueueHttp(coding.id, httpResponse(429, Map.of("Retry-After", "9"), "{\"error\":\"rate limit\"}"));
        service.enqueueHttp(official.id, httpResponse(200, Map.of(), "{\"ok\":true}"));

        var response = service.proxyChatCompletions(chatBody("claude-sonnet", false), "user-1", null, null);

        assertEquals(HTTPStatus.TOO_MANY_REQUESTS, response.status());
        assertEquals("9", response.header("Retry-After").orElse(null));
        assertEquals(List.of("coding-1"), service.calledProviderIds);
        assertFalse(service.modelFailover.isUnhealthy("coding-1", "claude-sonnet"));
        assertEquals(0, service.overflowCircuitBreaker.consecutiveQuotaFailures());

        // Policy enabled, but endpoint excluded from scopedEndpoints -> also stays on legacy path
        var narrowPolicy = policy(true, true, GatewayRoutingConstants.OVERFLOW_TRIGGER_QUOTA_ONLY,
                GatewayRoutingConstants.MISSING_MODEL_ALLOW_OFFICIAL_DIRECT, 3, 2);
        narrowPolicy.scopedEndpoints = List.of("messages");
        var narrowService = scriptedService(List.of(coding, official), List.of(codingModel, officialModel), narrowPolicy);
        narrowService.enqueueHttp(coding.id, httpResponse(429, Map.of("Retry-After", "7"), "{\"error\":\"rate limit\"}"));
        var unscopedResponse = narrowService.proxyChatCompletions(chatBody("claude-sonnet", false), "user-1", null, null);
        assertEquals(HTTPStatus.TOO_MANY_REQUESTS, unscopedResponse.status());
        assertEquals("7", unscopedResponse.header("Retry-After").orElse(null));
        assertEquals(List.of("coding-1"), narrowService.calledProviderIds);
        assertFalse(narrowService.modelFailover.isUnhealthy("coding-1", "claude-sonnet"));
    }

    @Test
    void externalQuotaFailureSwitchesToOverflowPoolWithSameLogicalModelId() throws Exception {
        var coding = pooledProvider("coding-1", "openai", "https://coding.example.com/v1",
                GatewayRoutingConstants.POOL_CODING, GatewayRoutingConstants.MODEL_MANAGEMENT_BINDINGS,
                Map.of("claude-sonnet", "neolink-sonnet"));
        var official = pooledProvider("official-1", "openai", "https://official.example.com/v1",
                GatewayRoutingConstants.POOL_OFFICIAL, GatewayRoutingConstants.MODEL_MANAGEMENT_EXPLICIT_ROWS, null);
        var canonical = model("claude-sonnet", official.id, "official-sonnet", List.of("chat.completions"), 100L);
        var enabledPolicy = policy(true, true, GatewayRoutingConstants.OVERFLOW_TRIGGER_QUOTA_ONLY,
                GatewayRoutingConstants.MISSING_MODEL_ALLOW_OFFICIAL_DIRECT, 3, 2);

        var service = scriptedService(List.of(coding, official), List.of(canonical), enabledPolicy);
        service.enqueueHttp(coding.id, httpResponse(400, Map.of(), "{\"error\":{\"message\":\"Your credit balance is too low\"}}"));
        service.enqueueHttp(official.id, httpResponse(200, Map.of(), "{\"id\":\"chatcmpl-official\"}"));
        service.enqueueHttp(official.id, httpResponse(200, Map.of(), "{\"id\":\"chatcmpl-official-2\"}"));

        var first = service.proxyChatCompletions(chatBody("claude-sonnet", false), "user-1", null, null);

        assertEquals(HTTPStatus.OK, first.status());
        assertEquals("chatcmpl-official", responseBody(first).get("id"));
        assertEquals(List.of("coding-1", "official-1"), service.calledProviderIds);
        assertEquals("neolink-sonnet", MAPPER.readValue(service.capturedRequests.get(0).body, GatewaySupport.MAP_TYPE).get("model"));
        assertEquals("official-sonnet", MAPPER.readValue(service.capturedRequests.get(1).body, GatewaySupport.MAP_TYPE).get("model"));
        assertTrue(service.modelFailover.isQuotaCooledDown("coding-1", "claude-sonnet"));

        // Second request skips cooled-down coding directly to official (zero extra coding call)
        var second = service.proxyChatCompletions(chatBody("claude-sonnet", false), "user-1", null, null);
        assertEquals(HTTPStatus.OK, second.status());
        assertEquals(List.of("coding-1", "official-1", "official-1"), service.calledProviderIds);
    }

    @Test
    void nonStreamingModelNotOpenRetriesTheSameModelInTheSamePool() throws Exception {
        var service = serviceWithTwoCodingProviders();
        service.enqueueHttp("coding-1", httpResponse(404, Map.of(), MODEL_NOT_OPEN));
        service.enqueueHttp("coding-2", httpResponse(200, Map.of(), "{\"id\":\"chatcmpl-second\"}"));

        var response = service.proxyChatCompletions(chatBody("claude-sonnet", false), "user-1", null, null);

        assertEquals(HTTPStatus.OK, response.status());
        assertEquals("chatcmpl-second", responseBody(response).get("id"));
        assertEquals(List.of("coding-1", "coding-2"), service.calledProviderIds);
        assertEquals("second-sonnet", MAPPER.readValue(service.capturedRequests.getLast().body, GatewaySupport.MAP_TYPE).get("model"));
        assertFalse(service.modelFailover.isQuotaCooledDown("coding-1", "claude-sonnet"));
    }

    @Test
    void nonStreamingModelNotOpenPreservesTheLast404WithoutOverflow() throws Exception {
        var service = serviceWithTwoCodingProviders();
        var lastBody = "{\"error\":{\"code\":\"ModelNotOpen\",\"message\":\"second provider\"}}";
        service.enqueueHttp("coding-1", httpResponse(404, Map.of(), MODEL_NOT_OPEN));
        service.enqueueHttp("coding-2", httpResponse(404, Map.of(), lastBody));

        var response = service.proxyChatCompletions(chatBody("claude-sonnet", false), "user-1", null, null);

        assertEquals(HTTPStatus.NOT_FOUND, response.status());
        assertEquals(lastBody, responseText(response));
        assertEquals(List.of("coding-1", "coding-2"), service.calledProviderIds);
    }

    @Test
    void modelNotOpenWithinAnOverflowPoolKeepsTheOriginalQuotaReason() {
        var coding = pooledProvider("coding", "openai", "https://coding.example.com/v1",
                GatewayRoutingConstants.POOL_CODING, GatewayRoutingConstants.MODEL_MANAGEMENT_BINDINGS, Map.of("flash", "coding-flash"));
        var first = pooledProvider("official-1", "openai", "https://first.example.com/v1",
                GatewayRoutingConstants.POOL_OFFICIAL, GatewayRoutingConstants.MODEL_MANAGEMENT_EXPLICIT_ROWS, null);
        var second = pooledProvider("official-2", "openai", "https://second.example.com/v1",
                GatewayRoutingConstants.POOL_OFFICIAL, GatewayRoutingConstants.MODEL_MANAGEMENT_EXPLICIT_ROWS, null);
        var models = List.of(model("flash", first.id, "flash-1", List.of("chat.completions"), 100L),
                model("flash", second.id, "flash-2", List.of("chat.completions"), 100L));
        var policy = GatewayRoutingPolicyService.defaultPolicyConfig();
        policy.enabled = Boolean.TRUE;
        var service = scriptedService(List.of(coding, first, second), models, policy);
        var alerts = mock(GatewayTrafficAlertService.class);
        service.configureTrafficAlerts(alerts);
        service.enqueueHttp(coding.id, httpResponse(429, Map.of(), "{}"));
        service.enqueueHttp(first.id, httpResponse(404, Map.of(), MODEL_NOT_OPEN));
        service.enqueueHttp(second.id, httpResponse(200, Map.of(), "{}"));

        var response = service.proxyChatCompletions(chatBody("flash", false), "user-1", null, null);

        assertEquals(HTTPStatus.OK, response.status());
        assertEquals(List.of(coding.id, first.id, second.id), service.calledProviderIds);
        verify(alerts).onOverflowServed(eq(GatewayTrafficPlane.EXTERNAL), any(), eq(GatewayRoutingConstants.FALLBACK_REASON_QUOTA_429));
    }

    @Test
    void streamingModelNotOpenRetriesOnlyBeforeTheFirstEvent() {
        var failure = new HTTPClientException("invalid sse response, statusCode=404, content-type=application/json; charset=utf-8, "
                + "body=" + MODEL_NOT_OPEN, "HTTP_REQUEST_FAILED");
        var service = serviceWithTwoCodingProviders();
        service.enqueueSseFailure("coding-1", failure);
        service.enqueueSseEvents("coding-2", List.of(
                new EventSource.Event(null, null, "{\"choices\":[{\"delta\":{\"content\":\"from second\"}}]}"),
                new EventSource.Event(null, null, "[DONE]")));
        var events = new CopyOnWriteArrayList<String>();

        service.streamToChannel(chatBody("claude-sonnet", true), GatewayEndpointType.CHAT_COMPLETIONS,
                mockChannel(events), "user-1", null, null);

        assertEquals(List.of("coding-1", "coding-2"), service.calledProviderIds);
        assertTrue(events.stream().anyMatch(event -> event.contains("from second")));

        var midStream = serviceWithTwoCodingProviders();
        midStream.enqueueSseSource("coding-1", emitThenFailSource(
                new EventSource.Event(null, null, "{\"choices\":[{\"delta\":{\"content\":\"partial\"}}]}"), failure));
        var partial = new CopyOnWriteArrayList<String>();
        assertThrows(HTTPClientException.class, () -> midStream.streamToChannel(chatBody("claude-sonnet", true),
                GatewayEndpointType.CHAT_COMPLETIONS, mockChannel(partial), "user-1", null, null));
        assertEquals(List.of("coding-1"), midStream.calledProviderIds);
        assertEquals(1, partial.size());
    }

    @Test
    void countMessageTokensUsesExternalPlanWhenPolicyIsActive() {
        var coding = pooledProvider("coding-1", "anthropic", "https://coding-anthropic.example.com",
                GatewayRoutingConstants.POOL_CODING, GatewayRoutingConstants.MODEL_MANAGEMENT_BINDINGS,
                Map.of("claude-sonnet", "neolink-claude"));
        var official = pooledProvider("official-1", "anthropic", "https://api.anthropic.com",
                GatewayRoutingConstants.POOL_OFFICIAL, GatewayRoutingConstants.MODEL_MANAGEMENT_EXPLICIT_ROWS, null);
        var canonical = model("claude-sonnet", official.id, "claude-sonnet-4-6", List.of("messages"), 10L);
        var enabledPolicy = policy(true, true, GatewayRoutingConstants.OVERFLOW_TRIGGER_QUOTA_ONLY,
                GatewayRoutingConstants.MISSING_MODEL_STRICT, 3, 2);

        var service = scriptedService(List.of(coding, official), List.of(canonical), enabledPolicy);
        service.enqueueHttp(coding.id, httpResponse(200, Map.of(), "{\"input_tokens\":42}"));

        var response = service.countMessageTokens(json(Map.of(
                "model", "claude-sonnet",
                "messages", List.of(Map.of("role", "user", "content", "hi")))));

        assertEquals(HTTPStatus.OK, response.status());
        assertEquals(List.of("coding-1"), service.calledProviderIds);
        assertEquals("https://coding-anthropic.example.com/v1/messages/count_tokens", service.capturedRequests.getFirst().uri);
    }

    @Test
    void nonQuotaErrorsDoNotSwitchPools() {
        var coding = pooledProvider("coding-1", "openai", "https://coding.example.com/v1",
                GatewayRoutingConstants.POOL_CODING, GatewayRoutingConstants.MODEL_MANAGEMENT_BINDINGS,
                Map.of("claude-sonnet", "neolink-sonnet"));
        var official = pooledProvider("official-1", "openai", "https://official.example.com/v1",
                GatewayRoutingConstants.POOL_OFFICIAL, GatewayRoutingConstants.MODEL_MANAGEMENT_EXPLICIT_ROWS, null);
        var canonical = model("claude-sonnet", official.id, "official-sonnet", List.of("chat.completions"), 100L);
        var outagePolicy = policy(true, true, GatewayRoutingConstants.OVERFLOW_TRIGGER_QUOTA_AND_OUTAGE,
                GatewayRoutingConstants.MISSING_MODEL_STRICT, 3, 2);

        var service = scriptedService(List.of(coding, official), List.of(canonical), outagePolicy);
        service.enqueueHttp(coding.id, httpResponse(400, Map.of(), "{\"error\":\"context length exceeded\"}"));
        service.enqueueHttp(coding.id, httpResponse(401, Map.of(), "{\"error\":\"invalid api key\"}"));

        var badRequest = service.proxyChatCompletions(chatBody("claude-sonnet", false), "user-1", null, null);
        assertEquals(HTTPStatus.BAD_REQUEST, badRequest.status());
        var unauthorized = service.proxyChatCompletions(chatBody("claude-sonnet", false), "user-1", null, null);
        assertEquals(HTTPStatus.UNAUTHORIZED, unauthorized.status());
        assertEquals(List.of("coding-1", "coding-1"), service.calledProviderIds);
    }

    @Test
    @SuppressWarnings("unchecked")
    void streamingToChannelSwitchesBeforeFirstEventAndPropagatesAfterFirstEvent() {
        var coding = pooledProvider("coding-1", "openai", "https://coding.example.com/v1",
                GatewayRoutingConstants.POOL_CODING, GatewayRoutingConstants.MODEL_MANAGEMENT_BINDINGS,
                Map.of("claude-sonnet", "neolink-sonnet"));
        var official = pooledProvider("official-1", "openai", "https://official.example.com/v1",
                GatewayRoutingConstants.POOL_OFFICIAL, GatewayRoutingConstants.MODEL_MANAGEMENT_EXPLICIT_ROWS, null);
        var canonical = model("claude-sonnet", official.id, "official-sonnet", List.of("chat.completions"), 100L);
        var enabledPolicy = policy(true, true, GatewayRoutingConstants.OVERFLOW_TRIGGER_QUOTA_ONLY,
                GatewayRoutingConstants.MISSING_MODEL_STRICT, 3, 2);

        // Case 1: failure before first event switches to official
        var preEventService = scriptedService(List.of(coding, official), List.of(canonical), enabledPolicy);
        preEventService.enqueueSseFailure(coding.id, new HTTPClientException(
                "invalid sse response, statusCode=429, content-type=application/json", "HTTP_REQUEST_FAILED"));
        preEventService.enqueueSseEvents(official.id, List.of(
                new EventSource.Event(null, null, "{\"choices\":[{\"delta\":{\"content\":\"from official\"}}]}"),
                new EventSource.Event(null, null, "[DONE]")));
        var events = new CopyOnWriteArrayList<String>();
        var channel = mockChannel(events);

        preEventService.streamToChannel(chatBody("claude-sonnet", true), GatewayEndpointType.CHAT_COMPLETIONS,
                channel, "user-1", null, null);

        assertEquals(List.of("coding-1", "official-1"), preEventService.calledProviderIds);
        assertTrue(events.stream().anyMatch(e -> e.contains("from official")));

        // Case 2: failure AFTER first event must NOT switch pools and must propagate
        var midStreamService = scriptedService(List.of(coding, official), List.of(canonical), enabledPolicy);
        midStreamService.enqueueSseSource(coding.id, emitThenFailSource(
                new EventSource.Event(null, null, "{\"choices\":[{\"delta\":{\"content\":\"partial\"}}]}"),
                new HTTPClientException("invalid sse response, statusCode=429, content-type=application/json", "HTTP_REQUEST_FAILED")));
        var midEvents = new CopyOnWriteArrayList<String>();
        var midChannel = mockChannel(midEvents);

        assertThrows(HTTPClientException.class, () -> midStreamService.streamToChannel(
                chatBody("claude-sonnet", true), GatewayEndpointType.CHAT_COMPLETIONS, midChannel, "user-1", null, null));

        assertEquals(List.of("coding-1"), midStreamService.calledProviderIds);
        assertEquals(1, midEvents.size());
    }

    @Test
    void bufferedStreamSwitchesBeforeFirstEventAndPropagatesAfterFirstEvent() throws Exception {
        var coding = pooledProvider("coding-1", "openai", "https://coding.example.com/v1",
                GatewayRoutingConstants.POOL_CODING, GatewayRoutingConstants.MODEL_MANAGEMENT_BINDINGS,
                Map.of("claude-sonnet", "neolink-sonnet"));
        var official = pooledProvider("official-1", "openai", "https://official.example.com/v1",
                GatewayRoutingConstants.POOL_OFFICIAL, GatewayRoutingConstants.MODEL_MANAGEMENT_EXPLICIT_ROWS, null);
        var canonical = model("claude-sonnet", official.id, "official-sonnet", List.of("chat.completions"), 100L);
        var enabledPolicy = policy(true, true, GatewayRoutingConstants.OVERFLOW_TRIGGER_QUOTA_ONLY,
                GatewayRoutingConstants.MISSING_MODEL_STRICT, 3, 2);

        var preEventService = scriptedService(List.of(coding, official), List.of(canonical), enabledPolicy);
        preEventService.enqueueSseFailure(coding.id, new HTTPClientException(
                "invalid sse response, statusCode=429, content-type=application/json", "HTTP_REQUEST_FAILED"));
        preEventService.enqueueSseEvents(official.id, List.of(
                new EventSource.Event(null, null, "{\"choices\":[{\"delta\":{\"content\":\"buffered official\"}}]}"),
                new EventSource.Event(null, null, "[DONE]")));

        var response = preEventService.proxyChatCompletions(chatBody("claude-sonnet", true), "user-1", null, null);
        assertEquals(HTTPStatus.OK, response.status());
        assertTrue(responseText(response).contains("buffered official"));
        assertEquals(List.of("coding-1", "official-1"), preEventService.calledProviderIds);

        var midStreamService = scriptedService(List.of(coding, official), List.of(canonical), enabledPolicy);
        midStreamService.enqueueSseSource(coding.id, emitThenFailSource(
                new EventSource.Event(null, null, "{\"choices\":[{\"delta\":{\"content\":\"partial\"}}]}"),
                new HTTPClientException("invalid sse response, statusCode=429, content-type=application/json", "HTTP_REQUEST_FAILED")));

        assertThrows(HTTPClientException.class, () -> midStreamService.proxyChatCompletions(
                chatBody("claude-sonnet", true), "user-1", null, null));
        assertEquals(List.of("coding-1"), midStreamService.calledProviderIds);
    }

    @Test
    void perAttemptRebuildChangesAnthropicBridgeAndProtocolAcrossPools() throws Exception {
        // Coding is OpenAI-compatible (needs AnthropicMessagesBridge); official is native Anthropic (no bridge)
        var coding = pooledProvider("coding-chat", "deepseek", "https://coding.example.com/v1",
                GatewayRoutingConstants.POOL_CODING, GatewayRoutingConstants.MODEL_MANAGEMENT_BINDINGS,
                Map.of("claude-sonnet", "neolink-sonnet"));
        var official = pooledProvider("official-anthropic", "anthropic", "https://api.anthropic.com",
                GatewayRoutingConstants.POOL_OFFICIAL, GatewayRoutingConstants.MODEL_MANAGEMENT_EXPLICIT_ROWS, null);
        var canonical = model("claude-sonnet", official.id, "claude-sonnet-4-6", List.of("messages"), 100L);
        var enabledPolicy = policy(true, true, GatewayRoutingConstants.OVERFLOW_TRIGGER_QUOTA_ONLY,
                GatewayRoutingConstants.MISSING_MODEL_STRICT, 3, 2);

        var service = scriptedService(List.of(coding, official), List.of(canonical), enabledPolicy);
        service.enqueueHttp(coding.id, httpResponse(429, Map.of("Retry-After", "5"), "{\"error\":\"rate limit\"}"));
        service.enqueueHttp(official.id, httpResponse(200, Map.of(),
                "{\"id\":\"msg_native\",\"type\":\"message\",\"role\":\"assistant\",\"content\":[{\"type\":\"text\",\"text\":\"native hello\"}]}"));

        var response = service.proxyMessages(json(Map.of(
                "model", "claude-sonnet",
                "max_tokens", 128,
                "system", "be brief",
                "messages", List.of(Map.of("role", "user", "content", "hi")))), "user-1", null, null);

        assertEquals(HTTPStatus.OK, response.status());
        assertEquals(List.of("coding-chat", "official-anthropic"), service.calledProviderIds);

        // Attempt 1 rebuilt as bridged OpenAI chat completions request
        var firstReq = service.capturedRequests.get(0);
        assertEquals("https://coding.example.com/v1/chat/completions", firstReq.uri);
        assertEquals("Bearer sk-test", firstReq.headers.get("Authorization"));
        var firstBody = MAPPER.readValue(firstReq.body, GatewaySupport.MAP_TYPE);
        assertEquals("neolink-sonnet", firstBody.get("model"));
        assertEquals("system", ((Map<?, ?>) ((List<?>) firstBody.get("messages")).getFirst()).get("role"));

        // Attempt 2 rebuilt as native Anthropic messages request
        var secondReq = service.capturedRequests.get(1);
        assertEquals("https://api.anthropic.com/v1/messages", secondReq.uri);
        assertEquals("sk-test", secondReq.headers.get("x-api-key"));
        assertEquals("2023-06-01", secondReq.headers.get("anthropic-version"));
        var secondBody = MAPPER.readValue(secondReq.body, GatewaySupport.MAP_TYPE);
        assertEquals("claude-sonnet-4-6", secondBody.get("model"));
        assertEquals("be brief", secondBody.get("system"));

        // Response came from native Anthropic so it was NOT re-translated through the OpenAI bridge
        var body = responseBody(response);
        assertEquals("msg_native", body.get("id"));

        // Reverse direction: native Anthropic coding fails 429 -> overflows to OpenAI/DeepSeek official (bridge becomes active)
        var codingAnthropic = pooledProvider("coding-anthropic", "anthropic", "https://coding-anthropic.example.com",
                GatewayRoutingConstants.POOL_CODING, GatewayRoutingConstants.MODEL_MANAGEMENT_BINDINGS,
                Map.of("claude-sonnet", "neolink-claude"));
        var officialOpenAi = pooledProvider("official-openai", "deepseek", "https://official.example.com/v1",
                GatewayRoutingConstants.POOL_OFFICIAL, GatewayRoutingConstants.MODEL_MANAGEMENT_EXPLICIT_ROWS, null);
        var openAiCanonical = model("claude-sonnet", officialOpenAi.id, "official-chat-sonnet",
                List.of("chat.completions"), 100L);
        var reverseService = scriptedService(List.of(codingAnthropic, officialOpenAi), List.of(openAiCanonical), enabledPolicy);
        reverseService.enqueueHttp(codingAnthropic.id, httpResponse(429, Map.of(), "{\"error\":\"rate limit\"}"));
        reverseService.enqueueHttp(officialOpenAi.id, httpResponse(200, Map.of(),
                "{\"id\":\"chatcmpl-9\",\"choices\":[{\"index\":0,\"message\":{\"role\":\"assistant\",\"content\":\"bridged back\"},\"finish_reason\":\"stop\"}]}"));

        var reverseResp = reverseService.proxyMessages(json(Map.of(
                "model", "claude-sonnet",
                "max_tokens", 128,
                "messages", List.of(Map.of("role", "user", "content", "hi")))), "user-1", null, null);
        assertEquals(HTTPStatus.OK, reverseResp.status());
        assertEquals("https://coding-anthropic.example.com/v1/messages", reverseService.capturedRequests.get(0).uri);
        assertEquals("https://official.example.com/v1/chat/completions", reverseService.capturedRequests.get(1).uri);
        var translatedBody = responseBody(reverseResp);
        assertEquals("message", translatedBody.get("type"));
        assertEquals("claude-sonnet", translatedBody.get("model"));
    }

    @Test
    void candidateFilteringSkipsUnsupportedNonPrimaryCandidates() {
        var coding = pooledProvider("coding-1", "openai", "https://coding.example.com/v1",
                GatewayRoutingConstants.POOL_CODING, GatewayRoutingConstants.MODEL_MANAGEMENT_EXPLICIT_ROWS, null);
        var primary = model("vision-primary", coding.id, "vision-primary", List.of("chat.completions"), 10L);
        primary.fallbackModelIds = List.of("text-only-fallback", "vision-fallback");
        var textOnly = model("text-only-fallback", coding.id, "text-only-fallback", List.of("chat.completions"), 20L);
        textOnly.supportsVision = Boolean.FALSE;
        var visionBackup = model("vision-fallback", coding.id, "vision-fallback", List.of("chat.completions"), 30L);
        visionBackup.supportsVision = Boolean.TRUE;
        var enabledPolicy = policy(true, false, GatewayRoutingConstants.OVERFLOW_TRIGGER_QUOTA_ONLY,
                GatewayRoutingConstants.MISSING_MODEL_STRICT, 3, 2);

        var service = scriptedService(List.of(coding), List.of(primary, textOnly, visionBackup), enabledPolicy);
        service.enqueueHttp(coding.id, httpResponse(503, Map.of(), "{\"error\":\"overloaded\"}"));
        service.enqueueHttp(coding.id, httpResponse(200, Map.of(), "{\"id\":\"from-vision-fallback\"}"));

        var visionBody = json(Map.of(
                "model", "vision-primary",
                "messages", List.of(Map.of("role", "user", "content", List.of(
                        Map.of("type", "image_url", "image_url", Map.of("url", "https://example.com/a.png")))))));

        var response = service.proxyChatCompletions(visionBody, "user-1", null, null);

        assertEquals(HTTPStatus.OK, response.status());
        assertEquals(2, service.capturedRequests.size());
        assertTrue(new String(service.capturedRequests.get(1).body, StandardCharsets.UTF_8).contains("vision-fallback"));

        // Non-empty tools skips fallback with supportsTools=false
        var noTools = model("no-tools-fallback", coding.id, "no-tools-fallback", List.of("chat.completions"), 20L);
        noTools.supportsTools = Boolean.FALSE;
        var withTools = model("with-tools-fallback", coding.id, "with-tools-fallback", List.of("chat.completions"), 30L);
        withTools.supportsTools = Boolean.TRUE;
        var toolsPrimary = model("tools-primary", coding.id, "tools-primary", List.of("chat.completions"), 10L);
        toolsPrimary.fallbackModelIds = List.of("no-tools-fallback", "with-tools-fallback");
        var toolsService = scriptedService(List.of(coding), List.of(toolsPrimary, noTools, withTools), enabledPolicy);
        toolsService.enqueueHttp(coding.id, httpResponse(503, Map.of(), "{\"error\":\"overloaded\"}"));
        toolsService.enqueueHttp(coding.id, httpResponse(200, Map.of(), "{\"id\":\"from-tools-fallback\"}"));

        var toolsBody = json(Map.of(
                "model", "tools-primary",
                "tools", List.of(Map.of("type", "function", "function", Map.of("name", "lookup"))),
                "messages", List.of(Map.of("role", "user", "content", "hi"))));
        var toolsResp = toolsService.proxyChatCompletions(toolsBody, "user-1", null, null);
        assertEquals(HTTPStatus.OK, toolsResp.status());
        assertEquals(2, toolsService.capturedRequests.size());
        assertTrue(new String(toolsService.capturedRequests.get(1).body, StandardCharsets.UTF_8).contains("with-tools-fallback"));
    }

    @Test
    void forwardsRetryAfterAndRateLimitHeadersOnDirectAndBridgedResponses() {
        var coding = pooledProvider("coding-1", "deepseek", "https://coding.example.com/v1",
                GatewayRoutingConstants.POOL_CODING, GatewayRoutingConstants.MODEL_MANAGEMENT_EXPLICIT_ROWS, null);
        var chatModel = model("deepseek-chat", coding.id, "deepseek-chat", List.of("chat.completions"), 10L);
        var noOverflowPolicy = policy(true, false, GatewayRoutingConstants.OVERFLOW_TRIGGER_QUOTA_ONLY,
                GatewayRoutingConstants.MISSING_MODEL_STRICT, 3, 2);

        var service = scriptedService(List.of(coding), List.of(chatModel), noOverflowPolicy);
        var headers = Map.of(
                "retry-after", "17",
                "x-ratelimit-reset-requests", "2s",
                "x-ratelimit-reset-tokens", "45s");
        service.enqueueHttp(coding.id, httpResponse(429, headers, "{\"error\":\"rate limit exceeded\"}"));
        service.enqueueHttp(coding.id, httpResponse(429, headers, "{\"error\":{\"message\":\"rate limit exceeded\"}}"));

        var direct = service.proxyChatCompletions(chatBody("deepseek-chat", false), "user-1", null, null);
        assertEquals(HTTPStatus.TOO_MANY_REQUESTS, direct.status());
        assertEquals("17", direct.header("Retry-After").orElse(null));
        assertEquals("2s", direct.header("x-ratelimit-reset-requests").orElse(null));
        assertEquals("45s", direct.header("x-ratelimit-reset-tokens").orElse(null));

        var bridged = service.proxyMessages(json(Map.of(
                "model", "deepseek-chat",
                "max_tokens", 64,
                "messages", List.of(Map.of("role", "user", "content", "hi")))), "user-1", null, null);
        assertEquals(HTTPStatus.TOO_MANY_REQUESTS, bridged.status());
        assertEquals("17", bridged.header("Retry-After").orElse(null));
        assertEquals("2s", bridged.header("x-ratelimit-reset-requests").orElse(null));
        assertEquals("45s", bridged.header("x-ratelimit-reset-tokens").orElse(null));
    }

    @Test
    void mapsTerminalQuotaExhaustionWhenNoOverflowAvailableAndPreservesStatusWhenOverflowAttempted() throws Exception {
        var coding = pooledProvider("coding-1", "openai", "https://coding.example.com/v1",
                GatewayRoutingConstants.POOL_CODING, GatewayRoutingConstants.MODEL_MANAGEMENT_BINDINGS,
                Map.of("claude-sonnet", "neolink-sonnet"));
        var official = pooledProvider("official-1", "openai", "https://official.example.com/v1",
                GatewayRoutingConstants.POOL_OFFICIAL, GatewayRoutingConstants.MODEL_MANAGEMENT_EXPLICIT_ROWS, null);
        var canonical = model("claude-sonnet", official.id, "official-sonnet", List.of("chat.completions"), 100L);

        // Case 1: overflow disabled + upstream 402 -> terminal non-retryable 403 with quota_exhausted body
        var noOverflowPolicy = policy(true, false, GatewayRoutingConstants.OVERFLOW_TRIGGER_QUOTA_ONLY,
                GatewayRoutingConstants.MISSING_MODEL_STRICT, 3, 2);
        var noOverflowService = scriptedService(List.of(coding, official), List.of(canonical), noOverflowPolicy);
        noOverflowService.enqueueHttp(coding.id, httpResponse(402, Map.of(), "{\"error\":\"insufficient balance\"}"));
        noOverflowService.enqueueHttp(coding.id, httpResponse(400, Map.of(), "{\"error\":\"credit balance too low\"}"));
        noOverflowService.enqueueHttp(coding.id, httpResponse(429, Map.of("Retry-After", "11"), "{\"error\":\"rate limit\"}"));

        var exhausted402 = noOverflowService.proxyChatCompletions(chatBody("claude-sonnet", false), "user-1", null, null);
        assertEquals(HTTPStatus.FORBIDDEN, exhausted402.status());
        var error402 = (Map<?, ?>) responseBody(exhausted402).get("error");
        assertEquals(GatewayProxyAttemptSupport.QUOTA_EXHAUSTED_CODE, error402.get("code"));
        assertEquals(GatewayProxyAttemptSupport.QUOTA_EXHAUSTED_MESSAGE, error402.get("message"));

        var exhaustedKeyword = noOverflowService.proxyChatCompletions(chatBody("claude-sonnet", false), "user-1", null, null);
        assertEquals(HTTPStatus.FORBIDDEN, exhaustedKeyword.status());

        var plain429 = noOverflowService.proxyChatCompletions(chatBody("claude-sonnet", false), "user-1", null, null);
        assertEquals(HTTPStatus.TOO_MANY_REQUESTS, plain429.status());
        assertEquals("11", plain429.header("Retry-After").orElse(null));

        // Case 2: overflow IS attempted and also fails -> preserve last upstream status & headers, do not rewrite
        var overflowPolicy = policy(true, true, GatewayRoutingConstants.OVERFLOW_TRIGGER_QUOTA_ONLY,
                GatewayRoutingConstants.MISSING_MODEL_STRICT, 3, 2);
        var overflowService = scriptedService(List.of(coding, official), List.of(canonical), overflowPolicy);
        overflowService.enqueueHttp(coding.id, httpResponse(402, Map.of(), "{\"error\":\"insufficient balance\"}"));
        overflowService.enqueueHttp(official.id, httpResponse(429, Map.of("Retry-After", "25"), "{\"error\":\"official busy\"}"));

        var bothFailed = overflowService.proxyChatCompletions(chatBody("claude-sonnet", false), "user-1", null, null);
        assertEquals(HTTPStatus.TOO_MANY_REQUESTS, bothFailed.status());
        assertEquals("25", bothFailed.header("Retry-After").orElse(null));
        assertEquals(List.of("coding-1", "official-1"), overflowService.calledProviderIds);
    }

    @Test
    void overflowCircuitBreakerOpensOnConsecutiveOverflowFailuresAndExcludesOverflowUntilProbeSucceeds() {
        var clock = new AtomicLong(0L);
        var sharedFailover = new GatewayModelFailover();
        var sharedBreaker = new GatewayOverflowCircuitBreaker(clock::get);

        var coding = pooledProvider("coding-1", "openai", "https://coding.example.com/v1",
                GatewayRoutingConstants.POOL_CODING, GatewayRoutingConstants.MODEL_MANAGEMENT_BINDINGS,
                Map.of("claude-sonnet", "neolink-sonnet"));
        var official = pooledProvider("official-1", "openai", "https://official.example.com/v1",
                GatewayRoutingConstants.POOL_OFFICIAL, GatewayRoutingConstants.MODEL_MANAGEMENT_EXPLICIT_ROWS, null);
        var canonical = model("claude-sonnet", official.id, "official-sonnet", List.of("chat.completions"), 100L);
        var enabledPolicy = policy(true, true, GatewayRoutingConstants.OVERFLOW_TRIGGER_QUOTA_ONLY,
                GatewayRoutingConstants.MISSING_MODEL_STRICT, 2, 2);

        var service = scriptedService(List.of(coding, official), List.of(canonical), enabledPolicy, sharedFailover, sharedBreaker);

        // Request 1: coding 429 -> official 429 (overflow quota failure #1)
        service.enqueueHttp(coding.id, httpResponse(429, Map.of("Retry-After", "5"), "{\"error\":\"rate limit\"}"));
        service.enqueueHttp(official.id, httpResponse(429, Map.of("Retry-After", "8"), "{\"error\":\"official rate limit\"}"));
        var first = service.proxyChatCompletions(chatBody("claude-sonnet", false), "user-1", null, null);
        assertEquals(HTTPStatus.TOO_MANY_REQUESTS, first.status());
        assertEquals(1, sharedBreaker.consecutiveQuotaFailures());
        assertFalse(sharedBreaker.isOpen());

        // Request 2: coding is cooled down so planner puts official first -> official 429 (overflow quota failure #2 -> opens breaker)
        service.enqueueHttp(official.id, httpResponse(429, Map.of("Retry-After", "8"), "{\"error\":\"official rate limit\"}"));
        service.enqueueHttp(coding.id, httpResponse(429, Map.of("Retry-After", "5"), "{\"error\":\"rate limit\"}"));
        var second = service.proxyChatCompletions(chatBody("claude-sonnet", false), "user-1", null, null);
        assertEquals(HTTPStatus.TOO_MANY_REQUESTS, second.status());
        assertTrue(sharedBreaker.isOpen());

        // Request 3 while breaker is OPEN: overflow is excluded from the plan, official is NOT called
        int callsBeforeOpen = service.calledProviderIds.size();
        service.enqueueHttp(coding.id, httpResponse(429, Map.of("Retry-After", "10"), "{\"error\":\"coding rate limit\"}"));
        var whileOpen = service.proxyChatCompletions(chatBody("claude-sonnet", false), "user-1", null, null);
        assertEquals(HTTPStatus.TOO_MANY_REQUESTS, whileOpen.status());
        assertEquals("10", whileOpen.header("Retry-After").orElse(null));
        assertEquals(List.of("coding-1"), service.calledProviderIds.subList(callsBeforeOpen, service.calledProviderIds.size()));

        // Advance clock past openMinutes: half-open probe hits official and succeeds -> breaker closes
        clock.addAndGet(Duration.ofMinutes(2).toNanos());
        service.enqueueHttp(official.id, httpResponse(200, Map.of(), "{\"id\":\"recovered\"}"));
        var recovered = service.proxyChatCompletions(chatBody("claude-sonnet", false), "user-1", null, null);
        assertEquals(HTTPStatus.OK, recovered.status());
        assertFalse(sharedBreaker.isOpen());
        assertEquals(0, sharedBreaker.consecutiveQuotaFailures());
    }

    @Test
    void sharedCooldownAndBreakerStateAreVisibleBetweenProxyAndLlmProvider() {
        var clock = new AtomicLong(0L);
        var sharedFailover = new GatewayModelFailover();
        var sharedBreaker = new GatewayOverflowCircuitBreaker(clock::get);

        var coding = pooledProvider("coding-1", "openai", "https://coding.example.com/v1",
                GatewayRoutingConstants.POOL_CODING, GatewayRoutingConstants.MODEL_MANAGEMENT_BINDINGS,
                Map.of("claude-sonnet", "neolink-sonnet"));
        var official = pooledProvider("official-1", "openai", "https://official.example.com/v1",
                GatewayRoutingConstants.POOL_OFFICIAL, GatewayRoutingConstants.MODEL_MANAGEMENT_EXPLICIT_ROWS, null);
        var canonical = model("claude-sonnet", official.id, "official-sonnet", List.of("chat.completions"), 100L);
        var enabledPolicy = policy(true, true, GatewayRoutingConstants.OVERFLOW_TRIGGER_QUOTA_ONLY,
                GatewayRoutingConstants.MISSING_MODEL_STRICT, 2, 2);

        var routingEngine = routingEngine(List.of(coding, official), List.of(canonical), enabledPolicy);
        var proxyService = new ScriptedProxyService();
        proxyService.routingEngine = routingEngine;
        proxyService.secretProtector = new GatewaySecretProtector("test-secret");
        proxyService.modelFailover = sharedFailover;
        proxyService.overflowCircuitBreaker = sharedBreaker;

        var llmCalled = new ArrayList<String>();
        var llmProvider = new ScriptedSharedLlmProvider(routingEngine, sharedFailover, sharedBreaker, llmCalled);
        llmProvider.setModalityRegistry((model, modality) -> ModalitySupport.SUPPORTED);

        // 1. Proxy path records quota cooldown on (coding-1, claude-sonnet)
        proxyService.enqueueHttp(coding.id, httpResponse(429, Map.of(), "{\"error\":\"rate limit\"}"));
        proxyService.enqueueHttp(official.id, httpResponse(200, Map.of(), "{\"id\":\"ok\"}"));
        assertEquals(HTTPStatus.OK, proxyService.proxyChatCompletions(chatBody("claude-sonnet", false), "user-1", null, null).status());

        // 2. GatewayLLMProvider (EXTERNAL) sees the shared cooldown and goes directly to official-1 without touching coding-1
        var llmResp = llmProvider.completionStream(
                CompletionRequest.of(List.of(Message.of(RoleType.USER, "hi")), null, null, "claude-sonnet", null),
                new DefaultStreamingCallback(), GatewayTrafficPlane.EXTERNAL);
        assertEquals("from official", llmResp.choices.getFirst().message.content);
        assertEquals(List.of("official-1:official-sonnet"), llmCalled);

        // 3. AGENT-plane 429 on official-1 does NOT trip the shared overflow circuit breaker
        assertThrows(HTTPClientException.class, () -> llmProvider.completion(
                CompletionRequest.of(List.of(Message.of(RoleType.USER, "hi")), null, null, "claude-sonnet", null)));
        assertEquals(0, sharedBreaker.consecutiveQuotaFailures());
        assertFalse(sharedBreaker.isOpen());
    }

    @Test
    void llmProviderQuotaFailureUpdatesSharedCooldownAndOverflowCircuitBreaker() {
        var clock = new AtomicLong(0L);
        var sharedFailover = new GatewayModelFailover();
        var sharedBreaker = new GatewayOverflowCircuitBreaker(clock::get);

        var coding = pooledProvider("coding-1", "openai", "https://coding.example.com/v1",
                GatewayRoutingConstants.POOL_CODING, GatewayRoutingConstants.MODEL_MANAGEMENT_BINDINGS,
                Map.of("claude-sonnet", "neolink-sonnet"));
        var official = pooledProvider("official-1", "openai", "https://official.example.com/v1",
                GatewayRoutingConstants.POOL_OFFICIAL, GatewayRoutingConstants.MODEL_MANAGEMENT_EXPLICIT_ROWS, null);
        var canonical = model("claude-sonnet", official.id, "official-sonnet", List.of("chat.completions"), 100L);
        var enabledPolicy = policy(true, true, GatewayRoutingConstants.OVERFLOW_TRIGGER_QUOTA_ONLY,
                GatewayRoutingConstants.MISSING_MODEL_STRICT, 2, 2);

        var routingEngine = routingEngine(List.of(coding, official), List.of(canonical), enabledPolicy);
        var proxyService = new ScriptedProxyService();
        proxyService.routingEngine = routingEngine;
        proxyService.secretProtector = new GatewaySecretProtector("test-secret");
        proxyService.modelFailover = sharedFailover;
        proxyService.overflowCircuitBreaker = sharedBreaker;

        var llmCalled = new ArrayList<String>();
        var llmProvider = new ScriptedSharedLlmProvider(routingEngine, sharedFailover, sharedBreaker, llmCalled);
        llmProvider.setModalityRegistry((model, modality) -> ModalitySupport.SUPPORTED);

        // 1. GatewayLLMProvider EXTERNAL hits coding 429 -> overflows to official (succeeds on 1st official call)
        var resp = llmProvider.completionStream(
                CompletionRequest.of(List.of(Message.of(RoleType.USER, "hi")), null, null, "claude-sonnet", null),
                new DefaultStreamingCallback(), GatewayTrafficPlane.EXTERNAL);
        assertEquals("from official", resp.choices.getFirst().message.content);
        assertEquals(List.of("coding-1:neolink-sonnet", "official-1:official-sonnet"), llmCalled);

        // 2. Proxy path sees the shared cooldown from GatewayLLMProvider and goes straight to official-1
        proxyService.enqueueHttp(official.id, httpResponse(200, Map.of(), "{\"id\":\"direct-official\"}"));
        assertEquals(HTTPStatus.OK, proxyService.proxyChatCompletions(chatBody("claude-sonnet", false), "user-1", null, null).status());
        assertEquals(List.of("official-1"), proxyService.calledProviderIds);

        // 3. Two consecutive overflow 429s through GatewayLLMProvider open the shared breaker for both paths
        assertThrows(HTTPClientException.class, () -> llmProvider.completionStream(
                CompletionRequest.of(List.of(Message.of(RoleType.USER, "hi")), null, null, "claude-sonnet", null),
                new DefaultStreamingCallback(), GatewayTrafficPlane.EXTERNAL));
        assertThrows(HTTPClientException.class, () -> llmProvider.completionStream(
                CompletionRequest.of(List.of(Message.of(RoleType.USER, "hi")), null, null, "claude-sonnet", null),
                new DefaultStreamingCallback(), GatewayTrafficPlane.EXTERNAL));
        assertTrue(sharedBreaker.isOpen());

        // Proxy path now excludes official-1 because the shared breaker is open
        proxyService.enqueueHttp(coding.id, httpResponse(429, Map.of("Retry-After", "6"), "{\"error\":\"rate limit\"}"));
        var blocked = proxyService.proxyChatCompletions(chatBody("claude-sonnet", false), "user-1", null, null);
        assertEquals(HTTPStatus.TOO_MANY_REQUESTS, blocked.status());
        assertEquals(List.of("official-1", "coding-1"), proxyService.calledProviderIds);
    }

    private ScriptedProxyService serviceWithTwoCodingProviders() {
        var first = pooledProvider("coding-1", "openai", "https://first.example.com/v1",
                GatewayRoutingConstants.POOL_CODING, GatewayRoutingConstants.MODEL_MANAGEMENT_BINDINGS,
                Map.of("claude-sonnet", "first-sonnet"));
        var second = pooledProvider("coding-2", "openai", "https://second.example.com/v1",
                GatewayRoutingConstants.POOL_CODING, GatewayRoutingConstants.MODEL_MANAGEMENT_BINDINGS,
                Map.of("claude-sonnet", "second-sonnet"));
        var official = pooledProvider("official-1", "openai", "https://official.example.com/v1",
                GatewayRoutingConstants.POOL_OFFICIAL, GatewayRoutingConstants.MODEL_MANAGEMENT_EXPLICIT_ROWS, null);
        var canonical = model("claude-sonnet", official.id, "official-sonnet", List.of("chat.completions"), 100L);
        var enabledPolicy = policy(true, true, GatewayRoutingConstants.OVERFLOW_TRIGGER_QUOTA_AND_OUTAGE,
                GatewayRoutingConstants.MISSING_MODEL_STRICT, 3, 2);
        return scriptedService(List.of(first, second, official), List.of(canonical), enabledPolicy);
    }

    private ScriptedProxyService scriptedService(List<GatewayProviderConfig> providers, List<GatewayModelConfig> models,
                                                 GatewayRoutingPolicyConfig policy) {
        return scriptedService(providers, models, policy, new GatewayModelFailover(), new GatewayOverflowCircuitBreaker());
    }

    private ScriptedProxyService scriptedService(List<GatewayProviderConfig> providers, List<GatewayModelConfig> models,
                                                 GatewayRoutingPolicyConfig policy, GatewayModelFailover failover,
                                                 GatewayOverflowCircuitBreaker breaker) {
        var service = new ScriptedProxyService();
        service.routingEngine = routingEngine(providers, models, policy);
        service.secretProtector = new GatewaySecretProtector("test-secret");
        service.modelFailover = failover;
        service.overflowCircuitBreaker = breaker;
        return service;
    }

    private GatewayRoutingEngine routingEngine(List<GatewayProviderConfig> providers, List<GatewayModelConfig> models,
                                               GatewayRoutingPolicyConfig policy) {
        var engine = new GatewayRoutingEngine();
        engine.providerStore = GatewayStoreTestSupport.providerStore(providers);
        engine.modelStore = GatewayStoreTestSupport.modelStore(models);
        engine.policyStore = GatewayStoreTestSupport.policyStore(policy);
        return engine;
    }

    private GatewayProviderConfig pooledProvider(String id, String type, String baseUrl, String pool,
                                                 String managementMode, Map<String, String> bindings) {
        var provider = new GatewayProviderConfig();
        provider.id = id;
        provider.name = id;
        provider.type = type;
        provider.baseUrl = baseUrl;
        provider.enabled = Boolean.TRUE;
        provider.allowPrivateNetwork = Boolean.TRUE;
        provider.pool = pool;
        provider.poolPriority = 100L;
        provider.modelManagementMode = managementMode;
        provider.modelBindings = bindings;
        provider.updatedAt = ZonedDateTime.now();
        provider.apiKeyEncrypted = new GatewaySecretProtector("test-secret").protect("sk-test");
        return provider;
    }

    private GatewayModelConfig model(String modelId, String providerId, String upstreamModel,
                                     List<String> endpoints, long priority) {
        var model = new GatewayModelConfig();
        model.id = modelId + "-" + providerId;
        model.modelId = modelId;
        model.providerId = providerId;
        model.upstreamModel = upstreamModel;
        model.endpointTypes = endpoints;
        model.enabled = Boolean.TRUE;
        model.priority = priority;
        return model;
    }

    private GatewayRoutingPolicyConfig policy(boolean enabled, boolean overflowEnabled, String overflowTrigger,
                                              String missingModelPolicy, int consecutiveFailures, int openMinutes) {
        var policy = GatewayRoutingPolicyService.defaultPolicyConfig();
        policy.enabled = enabled;
        var external = new GatewayPlaneRule();
        external.plane = GatewayRoutingConstants.PLANE_EXTERNAL;
        external.primaryPools = List.of(GatewayRoutingConstants.POOL_CODING);
        external.overflowEnabled = overflowEnabled;
        external.overflowPools = overflowEnabled ? List.of(GatewayRoutingConstants.POOL_OFFICIAL) : List.of();
        external.overflowTrigger = overflowTrigger;
        external.missingModelPolicy = missingModelPolicy;

        var agent = new GatewayPlaneRule();
        agent.plane = GatewayRoutingConstants.PLANE_AGENT;
        agent.primaryPools = List.of(GatewayRoutingConstants.POOL_OFFICIAL);
        agent.overflowEnabled = Boolean.FALSE;
        agent.overflowPools = List.of();
        agent.overflowTrigger = GatewayRoutingConstants.OVERFLOW_TRIGGER_QUOTA_ONLY;
        agent.missingModelPolicy = GatewayRoutingConstants.MISSING_MODEL_STRICT;

        policy.planes = List.of(external, agent);
        var breaker = new GatewayOverflowCircuitBreakerConfig();
        breaker.consecutiveQuotaFailures = consecutiveFailures;
        breaker.openMinutes = openMinutes;
        policy.overflowCircuitBreaker = breaker;
        return policy;
    }

    private byte[] chatBody(String model, boolean stream) {
        var body = new LinkedHashMap<String, Object>();
        body.put("model", model);
        if (stream) body.put("stream", Boolean.TRUE);
        body.put("messages", List.of(Map.of("role", "user", "content", "hi")));
        return json(body);
    }

    private HTTPResponse httpResponse(int statusCode, Map<String, String> headers, String body) {
        var merged = new LinkedHashMap<String, String>();
        merged.put("Content-Type", "application/json");
        merged.putAll(headers);
        return new HTTPResponse(statusCode, merged, body.getBytes(StandardCharsets.UTF_8));
    }

    @SuppressWarnings("unchecked")
    private RawSseChannel<?> mockChannel(List<String> recorded) {
        var channel = mock(RawSseChannel.class);
        doAnswer(invocation -> {
            recorded.add(invocation.getArgument(0) + ":" + invocation.getArgument(1));
            return Boolean.TRUE;
        }).when(channel).sendRawEvent(any(), any());
        return channel;
    }

    private EventSource emitThenFailSource(EventSource.Event firstEvent, RuntimeException error) {
        var source = mock(EventSource.class);
        when(source.iterator()).thenReturn(new EmitThenFailIterator(firstEvent, error));
        return source;
    }

    private Map<String, Object> responseBody(Response response) throws Exception {
        return MAPPER.readValue(responseBytes(response), GatewaySupport.MAP_TYPE);
    }

    private String responseText(Response response) throws Exception {
        return new String(responseBytes(response), StandardCharsets.UTF_8);
    }

    private byte[] responseBytes(Response response) throws Exception {
        Object body = ((ResponseImpl) response).body;
        var bytesField = body.getClass().getDeclaredField("bytes");
        bytesField.setAccessible(true);
        return (byte[]) bytesField.get(body);
    }

    private static final class EmitThenFailIterator implements Iterator<EventSource.Event> {
        private final EventSource.Event firstEvent;
        private final RuntimeException error;
        private int step;

        EmitThenFailIterator(EventSource.Event firstEvent, RuntimeException error) {
            this.firstEvent = firstEvent;
            this.error = error;
        }

        @Override
        public boolean hasNext() {
            if (step == 0) return true;
            throw error;
        }

        @Override
        public EventSource.Event next() {
            if (step > 0) throw new NoSuchElementException();
            step++;
            return firstEvent;
        }
    }

    private static final class ScriptedSharedLlmProvider extends GatewayLLMProvider {
        private final List<String> called;

        ScriptedSharedLlmProvider(GatewayRoutingEngine routingEngine, GatewayModelFailover failover,
                                  GatewayOverflowCircuitBreaker breaker, List<String> called) {
            super(new LLMProviderConfig(null, null, null), routingEngine,
                    new GatewaySecretProtector("test-secret"), null, failover, breaker);
            this.called = called;
        }

        @Override
        LiteLLMProvider createUpstreamProvider(GatewayProviderConfig provider, String upstreamModel, String endpoint) {
            return new ScriptedSharedUpstream(provider, called);
        }
    }

    private static final class ScriptedSharedUpstream extends LiteLLMProvider {
        private final GatewayProviderConfig provider;
        private final List<String> called;

        ScriptedSharedUpstream(GatewayProviderConfig provider, List<String> called) {
            super(new LLMProviderConfig(null, null, null), provider.baseUrl, "sk-test");
            this.provider = provider;
            this.called = called;
        }

        @Override
        public CompletionResponse delegateCompletionStream(CompletionRequest dto, StreamingCallback callback) {
            called.add(provider.id + ":" + dto.model);
            if ("official-1".equals(provider.id) && called.stream().filter(c -> c.startsWith("official-1:")).count() == 1) {
                return CompletionResponse.of(List.of(Choice.of(FinishReason.STOP,
                        Message.of(RoleType.ASSISTANT, "from official"))), new Usage(1, 1, 2));
            }
            throw new HTTPClientException("invalid sse response, statusCode=429, content-type=application/json",
                    "HTTP_REQUEST_FAILED");
        }
    }

    private static final class ScriptedProxyService extends GatewayProxyService {
        final List<String> calledProviderIds = new ArrayList<>();
        final List<HTTPRequest> capturedRequests = new ArrayList<>();
        final Map<String, Queue<Function<HTTPRequest, HTTPResponse>>> httpQueues = new LinkedHashMap<>();
        final Map<String, Queue<Function<HTTPRequest, EventSource>>> sseQueues = new LinkedHashMap<>();

        void enqueueHttp(String providerId, HTTPResponse response) {
            httpQueues.computeIfAbsent(providerId, ignored -> new ArrayDeque<>()).add(req -> response);
        }

        void enqueueSseEvents(String providerId, List<EventSource.Event> events) {
            var source = mock(EventSource.class);
            when(source.iterator()).thenReturn(events.iterator());
            enqueueSseSource(providerId, source);
        }

        void enqueueSseSource(String providerId, EventSource source) {
            sseQueues.computeIfAbsent(providerId, ignored -> new ArrayDeque<>()).add(req -> source);
        }

        void enqueueSseFailure(String providerId, RuntimeException error) {
            sseQueues.computeIfAbsent(providerId, ignored -> new ArrayDeque<>()).add(req -> {
                throw error;
            });
        }

        @Override
        HTTPResponse execute(HTTPRequest request, GatewayProviderConfig provider) {
            calledProviderIds.add(provider.id);
            capturedRequests.add(request);
            var queue = httpQueues.get(provider.id);
            if (queue == null || queue.isEmpty()) {
                throw new AssertionError("no scripted HTTP response for provider: " + provider.id);
            }
            return queue.remove().apply(request);
        }

        @Override
        EventSource sse(HTTPRequest request, GatewayProviderConfig provider) {
            calledProviderIds.add(provider.id);
            capturedRequests.add(request);
            var queue = sseQueues.get(provider.id);
            if (queue == null || queue.isEmpty()) {
                throw new AssertionError("no scripted SSE response for provider: " + provider.id);
            }
            return queue.remove().apply(request);
        }
    }
}
