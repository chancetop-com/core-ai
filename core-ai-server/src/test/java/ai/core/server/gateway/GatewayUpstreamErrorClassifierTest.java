package ai.core.server.gateway;

import ai.core.agent.CancellationException;
import ai.core.api.server.gateway.GatewayRoutingConstants;
import ai.core.llm.providers.LLMStreamException;
import ai.core.server.domain.GatewayProviderConfig;
import core.framework.http.HTTPClientException;
import core.framework.http.HTTPResponse;
import org.junit.jupiter.api.Test;

import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GatewayUpstreamErrorClassifierTest {
    private static final List<String> DEFAULT_KEYWORDS = GatewayRoutingPolicyService.DEFAULT_QUOTA_ERROR_KEYWORDS;

    @Test
    void classifiesHttpResponsesAcrossQuotaAuthClientAndOutageCategories() {
        var plain429 = GatewayUpstreamErrorClassifier.classify(
                httpResponse(429, Map.of("Retry-After", "12"), "{\"error\":\"rate limit exceeded\"}"), DEFAULT_KEYWORDS);
        assertEquals(GatewayUpstreamErrorClassifier.Category.QUOTA_OR_RATE_LIMIT, plain429.category());
        assertFalse(plain429.terminalQuotaExhaustion());
        assertEquals("12", plain429.retryAfter());

        var balance429 = GatewayUpstreamErrorClassifier.classify(
                httpResponse(429, Map.of(), "{\"error\":{\"code\":\"insufficient_quota\"}}"), DEFAULT_KEYWORDS);
        assertEquals(GatewayUpstreamErrorClassifier.Category.QUOTA_OR_RATE_LIMIT, balance429.category());
        assertTrue(balance429.terminalQuotaExhaustion());

        var status402 = GatewayUpstreamErrorClassifier.classify(
                httpResponse(402, Map.of(), "{\"error\":\"payment required\"}"), List.of());
        assertEquals(GatewayUpstreamErrorClassifier.Category.QUOTA_OR_RATE_LIMIT, status402.category());
        assertTrue(status402.terminalQuotaExhaustion());

        var quota400 = GatewayUpstreamErrorClassifier.classify(
                httpResponse(400, Map.of(), "{\"error\":{\"message\":\"Your credit balance is too low\"}}"), DEFAULT_KEYWORDS);
        assertEquals(GatewayUpstreamErrorClassifier.Category.QUOTA_OR_RATE_LIMIT, quota400.category());
        assertTrue(quota400.terminalQuotaExhaustion());

        var quota403Custom = GatewayUpstreamErrorClassifier.classify(
                httpResponse(403, Map.of(), "{\"error\":\"team-plan-cap-reached\"}"), List.of("team-plan-cap-reached"));
        assertEquals(GatewayUpstreamErrorClassifier.Category.QUOTA_OR_RATE_LIMIT, quota403Custom.category());
        assertTrue(quota403Custom.terminalQuotaExhaustion());

        var auth401 = GatewayUpstreamErrorClassifier.classify(
                httpResponse(401, Map.of(), "{\"error\":\"invalid api key\"}"), DEFAULT_KEYWORDS);
        assertEquals(GatewayUpstreamErrorClassifier.Category.AUTH_ERROR, auth401.category());
        assertFalse(auth401.terminalQuotaExhaustion());

        var auth403 = GatewayUpstreamErrorClassifier.classify(
                httpResponse(403, Map.of(), "{\"error\":\"forbidden\"}"), DEFAULT_KEYWORDS);
        assertEquals(GatewayUpstreamErrorClassifier.Category.AUTH_ERROR, auth403.category());

        for (var code : List.of(400, 404, 413, 422)) {
            var client = GatewayUpstreamErrorClassifier.classify(
                    httpResponse(code, Map.of(), "{\"error\":\"invalid request\"}"), DEFAULT_KEYWORDS);
            assertEquals(GatewayUpstreamErrorClassifier.Category.CLIENT_ERROR, client.category());
            assertFalse(client.shouldRecordCooldown());
        }

        for (var code : List.of(408, 425, 500, 502, 503, 504)) {
            var outage = GatewayUpstreamErrorClassifier.classify(
                    httpResponse(code, Map.of(), "{\"error\":\"unavailable\"}"), DEFAULT_KEYWORDS);
            assertEquals(GatewayUpstreamErrorClassifier.Category.OUTAGE, outage.category());
            assertTrue(outage.shouldRecordCooldown());
        }
    }

    @Test
    void classifiesThrowablesConsistentlyWithHttpResponses() {
        assertEquals(GatewayUpstreamErrorClassifier.Category.QUOTA_OR_RATE_LIMIT,
                GatewayUpstreamErrorClassifier.classify(statusError(429), DEFAULT_KEYWORDS).category());
        assertEquals(GatewayUpstreamErrorClassifier.Category.QUOTA_OR_RATE_LIMIT,
                GatewayUpstreamErrorClassifier.classify(statusError(402), List.of()).category());
        assertEquals(GatewayUpstreamErrorClassifier.Category.QUOTA_OR_RATE_LIMIT,
                GatewayUpstreamErrorClassifier.classify(
                        new HTTPClientException("invalid sse response, statusCode=400, body=credit balance low", "HTTP_REQUEST_FAILED"),
                        DEFAULT_KEYWORDS).category());
        assertEquals(GatewayUpstreamErrorClassifier.Category.AUTH_ERROR,
                GatewayUpstreamErrorClassifier.classify(statusError(401), DEFAULT_KEYWORDS).category());
        assertEquals(GatewayUpstreamErrorClassifier.Category.CLIENT_ERROR,
                GatewayUpstreamErrorClassifier.classify(statusError(400), DEFAULT_KEYWORDS).category());
        assertEquals(GatewayUpstreamErrorClassifier.Category.OUTAGE,
                GatewayUpstreamErrorClassifier.classify(statusError(503), DEFAULT_KEYWORDS).category());
        assertEquals(GatewayUpstreamErrorClassifier.Category.OUTAGE,
                GatewayUpstreamErrorClassifier.classify(new SocketTimeoutException("read timed out"), DEFAULT_KEYWORDS).category());
        assertEquals(GatewayUpstreamErrorClassifier.Category.CANCELLED,
                GatewayUpstreamErrorClassifier.classify(new CancellationException(), DEFAULT_KEYWORDS).category());
        assertEquals(GatewayUpstreamErrorClassifier.Category.CLIENT_ERROR,
                GatewayUpstreamErrorClassifier.classify(new LLMStreamException("invalid request: bad schema"), DEFAULT_KEYWORDS).category());
        assertEquals(GatewayUpstreamErrorClassifier.Category.OUTAGE,
                GatewayUpstreamErrorClassifier.classify(new LLMStreamException("upstream overloaded"), DEFAULT_KEYWORDS).category());
    }

    @Test
    void modelNotOpenOnlyAdvancesToAnotherProviderForTheSameModelInTheSamePool() {
        var body = "{\"error\": {\"message\": \"not activated\", \"code\": \"ModelNotOpen\"}}";
        var failure = GatewayUpstreamErrorClassifier.classify(httpResponse(404, Map.of(), body), DEFAULT_KEYWORDS);
        var stream = new HTTPClientException("invalid sse response, statusCode=404, content-type=application/json; charset=utf-8, body=" + body,
                "HTTP_REQUEST_FAILED");
        assertEquals(failure, GatewayUpstreamErrorClassifier.classify(new RuntimeException("wrapped", stream), DEFAULT_KEYWORDS));
        assertFalse(failure.shouldRecordCooldown());
        assertFalse(failure.terminalQuotaExhaustion());
        assertNull(GatewayUpstreamErrorClassifier.crossPoolReason(failure));
        assertFalse(GatewayUpstreamErrorClassifier.retryableLegacy(stream));

        var first = attempt("coding-1", "coding", false, AttemptStage.PRIMARY_POOL);
        var other = attempt("coding-2", "coding", false, AttemptStage.PRIMARY_POOL);
        var fallback = new PlannedAttempt(other.provider(), "other-model", "upstream", null, "coding", false, AttemptStage.IN_POOL_FALLBACK_MODEL);
        var secondPool = attempt("official-1", "official", false, AttemptStage.PRIMARY_POOL);
        var overflow = attempt("official-2", "official", true, AttemptStage.CROSS_POOL_OVERFLOW);
        var trigger = GatewayRoutingConstants.OVERFLOW_TRIGGER_QUOTA_AND_OUTAGE;
        for (var plane : GatewayTrafficPlane.values()) {
            var candidates = List.of(first, first, fallback, secondPool, overflow, other);
            assertEquals(5, GatewayUpstreamErrorClassifier.nextEligibleAttemptIndex(candidates, 0, failure, trigger, plane));
            assertEquals(-1, GatewayUpstreamErrorClassifier.nextEligibleAttemptIndex(candidates.subList(0, 5), 0, failure, trigger, plane));
        }
    }

    @Test
    void requiresAnExactStructuredModelNotOpenCodeOn404() {
        assertEquals(GatewayUpstreamErrorClassifier.Category.CLIENT_ERROR,
                GatewayUpstreamErrorClassifier.classify(statusError(404), DEFAULT_KEYWORDS).category());
        for (var body : List.of("", "ModelNotOpen", "{\"code\":\"ModelNotOpen\"}",
                "{\"error\":{\"message\":\"ModelNotOpen\"}}", "{\"error\":{\"code\":\"ModelNotOpenYet\"}}",
                "{\"error\":{\"code\":\"Other\",\"code\":\"ModelNotOpen\"}}",
                "{\"error\":{\"code\":\"ModelNotOpen\"}", "{\"error\":{\"code\":\"ModelNotOpen\"}} trailing")) {
            var response = httpResponse(404, Map.of(), body);
            var stream = new HTTPClientException("invalid sse response, statusCode=404, body=" + body, "HTTP_REQUEST_FAILED");
            assertEquals(GatewayUpstreamErrorClassifier.Category.CLIENT_ERROR,
                    GatewayUpstreamErrorClassifier.classify(response, DEFAULT_KEYWORDS).category(), body);
            assertEquals(GatewayUpstreamErrorClassifier.Category.CLIENT_ERROR,
                    GatewayUpstreamErrorClassifier.classify(stream, DEFAULT_KEYWORDS).category(), body);
        }
        var body = "{\"error\":{\"code\":\"ModelNotOpen\"}}";
        assertEquals(GatewayUpstreamErrorClassifier.Category.CLIENT_ERROR,
                GatewayUpstreamErrorClassifier.classify(httpResponse(400, Map.of(), body), DEFAULT_KEYWORDS).category());
        assertEquals(GatewayUpstreamErrorClassifier.Category.AUTH_ERROR,
                GatewayUpstreamErrorClassifier.classify(httpResponse(403, Map.of(), body), DEFAULT_KEYWORDS).category());
        assertEquals(GatewayUpstreamErrorClassifier.Category.CLIENT_ERROR,
                GatewayUpstreamErrorClassifier.classify(new RuntimeException("statusCode=404, body=" + body), DEFAULT_KEYWORDS).category());
    }

    @Test
    void enforcesAdvanceRulesAcrossPoolsPlanesAndTriggers() {
        var primary = attempt("coding-1", "coding", false, AttemptStage.PRIMARY_POOL);
        var inPoolSecond = attempt("coding-2", "coding", false, AttemptStage.PRIMARY_POOL);
        var overflow = attempt("official-1", "official", true, AttemptStage.CROSS_POOL_OVERFLOW);
        var overflowSecond = attempt("official-2", "official", true, AttemptStage.CROSS_POOL_OVERFLOW);

        var quota = GatewayUpstreamErrorClassifier.classify(statusError(429), DEFAULT_KEYWORDS);
        var outage = GatewayUpstreamErrorClassifier.classify(statusError(503), DEFAULT_KEYWORDS);
        var auth = GatewayUpstreamErrorClassifier.classify(statusError(401), DEFAULT_KEYWORDS);
        var client = GatewayUpstreamErrorClassifier.classify(statusError(400), DEFAULT_KEYWORDS);

        // Quota switches both in-pool and cross-pool on EXTERNAL, never cross-pool on AGENT
        assertTrue(GatewayUpstreamErrorClassifier.canAdvanceTo(primary, inPoolSecond, quota,
                GatewayRoutingConstants.OVERFLOW_TRIGGER_QUOTA_ONLY, GatewayTrafficPlane.EXTERNAL));
        assertTrue(GatewayUpstreamErrorClassifier.canAdvanceTo(primary, overflow, quota,
                GatewayRoutingConstants.OVERFLOW_TRIGGER_QUOTA_ONLY, GatewayTrafficPlane.EXTERNAL));
        assertFalse(GatewayUpstreamErrorClassifier.canAdvanceTo(primary, overflow, quota,
                GatewayRoutingConstants.OVERFLOW_TRIGGER_QUOTA_ONLY, GatewayTrafficPlane.AGENT));

        // Outage switches in-pool, crosses pool only under QUOTA_AND_OUTAGE, and advances between overflow providers
        assertTrue(GatewayUpstreamErrorClassifier.canAdvanceTo(primary, inPoolSecond, outage,
                GatewayRoutingConstants.OVERFLOW_TRIGGER_QUOTA_ONLY, GatewayTrafficPlane.EXTERNAL));
        assertFalse(GatewayUpstreamErrorClassifier.canAdvanceTo(primary, overflow, outage,
                GatewayRoutingConstants.OVERFLOW_TRIGGER_QUOTA_ONLY, GatewayTrafficPlane.EXTERNAL));
        assertTrue(GatewayUpstreamErrorClassifier.canAdvanceTo(primary, overflow, outage,
                GatewayRoutingConstants.OVERFLOW_TRIGGER_QUOTA_AND_OUTAGE, GatewayTrafficPlane.EXTERNAL));
        assertTrue(GatewayUpstreamErrorClassifier.canAdvanceTo(overflow, overflowSecond, outage,
                GatewayRoutingConstants.OVERFLOW_TRIGGER_QUOTA_ONLY, GatewayTrafficPlane.EXTERNAL));

        // Auth and client errors never cross pools, even under QUOTA_AND_OUTAGE
        assertFalse(GatewayUpstreamErrorClassifier.canAdvanceTo(primary, overflow, auth,
                GatewayRoutingConstants.OVERFLOW_TRIGGER_QUOTA_AND_OUTAGE, GatewayTrafficPlane.EXTERNAL));
        assertFalse(GatewayUpstreamErrorClassifier.canAdvanceTo(primary, inPoolSecond, auth,
                GatewayRoutingConstants.OVERFLOW_TRIGGER_QUOTA_AND_OUTAGE, GatewayTrafficPlane.EXTERNAL));
        assertFalse(GatewayUpstreamErrorClassifier.canAdvanceTo(primary, inPoolSecond, client,
                GatewayRoutingConstants.OVERFLOW_TRIGGER_QUOTA_AND_OUTAGE, GatewayTrafficPlane.EXTERNAL));
        assertFalse(GatewayUpstreamErrorClassifier.canAdvanceTo(primary, overflow, client,
                GatewayRoutingConstants.OVERFLOW_TRIGGER_QUOTA_AND_OUTAGE, GatewayTrafficPlane.EXTERNAL));
    }

    @Test
    void crossPoolReasonNamesWhyAFailureJustifiesOverflow() {
        var quota429 = GatewayUpstreamErrorClassifier.classify(statusError(429), DEFAULT_KEYWORDS);
        assertEquals(GatewayRoutingConstants.FALLBACK_REASON_QUOTA_429,
                GatewayUpstreamErrorClassifier.crossPoolReason(quota429));

        var quotaBody = GatewayUpstreamErrorClassifier.classify(
                httpResponse(403, Map.of(), "{\"error\":\"insufficient balance\"}"), DEFAULT_KEYWORDS);
        assertEquals(GatewayRoutingConstants.FALLBACK_REASON_QUOTA_BODY,
                GatewayUpstreamErrorClassifier.crossPoolReason(quotaBody));

        var outage = GatewayUpstreamErrorClassifier.classify(statusError(503), DEFAULT_KEYWORDS);
        assertEquals(GatewayRoutingConstants.FALLBACK_REASON_OUTAGE,
                GatewayUpstreamErrorClassifier.crossPoolReason(outage));

        // a failure that can never lead to an overflow attempt carries no reason
        assertNull(GatewayUpstreamErrorClassifier.crossPoolReason(
                GatewayUpstreamErrorClassifier.classify(statusError(401), DEFAULT_KEYWORDS)));
        assertNull(GatewayUpstreamErrorClassifier.crossPoolReason(
                GatewayUpstreamErrorClassifier.classify(statusError(400), DEFAULT_KEYWORDS)));
        assertNull(GatewayUpstreamErrorClassifier.crossPoolReason(null));
    }

    private HTTPResponse httpResponse(int statusCode, Map<String, String> headers, String body) {
        return new HTTPResponse(statusCode, headers, body.getBytes(StandardCharsets.UTF_8));
    }

    private HTTPClientException statusError(int statusCode) {
        return new HTTPClientException("invalid sse response, statusCode=" + statusCode + ", content-type=application/json",
                "HTTP_REQUEST_FAILED");
    }

    private PlannedAttempt attempt(String providerId, String pool, boolean crossPoolOverflow, AttemptStage stage) {
        var provider = new GatewayProviderConfig();
        provider.id = providerId;
        provider.name = providerId;
        provider.pool = pool;
        return new PlannedAttempt(provider, "claude-sonnet", "claude-sonnet", null, pool, crossPoolOverflow, stage);
    }
}
