package ai.core.server.gateway;

import ai.core.api.server.gateway.GatewayRoutingConstants;
import ai.core.server.domain.GatewayProviderConfig;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GatewayRoutingTraceTest {
    @Test
    void primaryAttemptRecordsPlaneAndPoolWithoutOverflowFields() {
        var routing = GatewayRoutingTrace.of(GatewayTrafficPlane.EXTERNAL,
                attempt("coding-1", "coding", false, AttemptStage.PRIMARY_POOL),
                List.of("coding"), null, null);

        assertEquals("external", routing.plane());
        assertEquals("coding", routing.pool());
        assertNull(routing.requestedPool());
        assertFalse(routing.crossPoolFallback());
        assertNull(routing.fallbackReason());
    }

    @Test
    void overflowAttemptRecordsTheRequestedPoolAndTheFailureThatPushedItThere() {
        var routing = GatewayRoutingTrace.of(GatewayTrafficPlane.EXTERNAL,
                attempt("official-1", "official", true, AttemptStage.CROSS_POOL_OVERFLOW),
                List.of("coding", "backup"), null, GatewayRoutingConstants.FALLBACK_REASON_QUOTA_429);

        assertEquals("official", routing.pool());
        assertEquals("coding", routing.requestedPool());
        assertTrue(routing.crossPoolFallback());
        assertEquals(GatewayRoutingConstants.FALLBACK_REASON_QUOTA_429, routing.fallbackReason());
    }

    @Test
    void planLevelReasonWinsOverTheFailureThatHappenedBeforeOverflow() {
        var routing = GatewayRoutingTrace.of(GatewayTrafficPlane.EXTERNAL,
                attempt("official-1", "official", true, AttemptStage.MISSING_MODEL_DIRECT),
                List.of("coding"), GatewayRoutingConstants.FALLBACK_REASON_MISSING_MODEL_DIRECT,
                GatewayRoutingConstants.FALLBACK_REASON_OUTAGE);

        assertEquals(GatewayRoutingConstants.FALLBACK_REASON_MISSING_MODEL_DIRECT, routing.fallbackReason());
    }

    @Test
    void inPoolFallbackIsNotACrossPoolFallback() {
        var routing = GatewayRoutingTrace.of(GatewayTrafficPlane.EXTERNAL,
                attempt("coding-2", "coding", false, AttemptStage.IN_POOL_FALLBACK_MODEL),
                List.of("coding"), null, GatewayRoutingConstants.FALLBACK_REASON_OUTAGE);

        assertFalse(routing.crossPoolFallback());
        assertNull(routing.requestedPool());
        assertNull(routing.fallbackReason());
    }

    @Test
    void legacyRoutingHasNoPoolPlanningButStillNamesThePlane() {
        var routing = GatewayRoutingTrace.legacy(GatewayTrafficPlane.AGENT, null);

        assertEquals("agent", routing.plane());
        assertEquals(GatewayRoutingConstants.POOL_DEFAULT, routing.pool());
        assertNull(routing.requestedPool());
        assertFalse(routing.crossPoolFallback());
        assertNull(routing.fallbackReason());
    }

    private PlannedAttempt attempt(String providerId, String pool, boolean crossPoolOverflow, AttemptStage stage) {
        var provider = new GatewayProviderConfig();
        provider.id = providerId;
        provider.name = providerId;
        provider.pool = pool;
        return new PlannedAttempt(provider, "deepseek-flash", "deepseek-flash", null, pool, crossPoolOverflow, stage);
    }
}
