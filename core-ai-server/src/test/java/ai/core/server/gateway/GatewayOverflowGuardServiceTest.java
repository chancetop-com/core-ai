package ai.core.server.gateway;

import ai.core.api.server.gateway.GatewayOverflowStatsRequest;
import ai.core.api.server.gateway.GatewayRoutingConstants;
import ai.core.api.server.gateway.GatewayRoutingPolicyView;
import ai.core.server.domain.GatewayRoutingPolicyConfig;
import ai.core.server.domain.User;
import ai.core.server.trace.CrossPoolOverflowStats;
import ai.core.server.trace.TraceStore;
import ai.core.server.user.UserStore;
import core.framework.web.exception.BadRequestException;
import core.framework.web.exception.ForbiddenException;
import org.junit.jupiter.api.Test;

import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Overflow guard: statistics mapping, window clamping, admin enforcement and the kill switch semantics.
 *
 * @author stephen
 */
class GatewayOverflowGuardServiceTest {
    private static User admin() {
        var user = new User();
        user.id = "admin-1";
        user.role = "admin";
        return user;
    }

    private static GatewayRoutingPolicyConfig policy(boolean externalOverflowEnabled) {
        var policy = GatewayRoutingPolicyService.defaultPolicyConfig();
        policy.enabled = Boolean.TRUE;
        for (var rule : policy.planes) {
            if (GatewayRoutingConstants.PLANE_EXTERNAL.equals(rule.plane)) rule.overflowEnabled = externalOverflowEnabled;
        }
        return policy;
    }

    private final GatewayRoutingPolicyService routingPolicyService = mock(GatewayRoutingPolicyService.class);
    private final TraceStore traceStore = mock(TraceStore.class);
    private final UserStore userStore = mock(UserStore.class);
    private final GatewayOverflowGuardService service = new GatewayOverflowGuardService();

    GatewayOverflowGuardServiceTest() {
        service.routingPolicyService = routingPolicyService;
        service.overflowCircuitBreaker = new GatewayOverflowCircuitBreaker();
        service.traceStore = traceStore;
        service.userStore = userStore;
    }

    private void stubAdmin() {
        when(userStore.get("admin-1")).thenReturn(Optional.of(admin()));
    }

    @Test
    void statsMapPersistedOverflowAndLiveBreakerState() {
        stubAdmin();
        when(routingPolicyService.get()).thenReturn(policy(true));
        var lastOverflow = ZonedDateTime.now(ZoneOffset.UTC).minusMinutes(5);
        when(traceStore.crossPoolOverflowStats(any(), any())).thenReturn(new CrossPoolOverflowStats(7L, lastOverflow,
                List.of(new CrossPoolOverflowStats.ReasonCount("quota_429", 5L),
                        new CrossPoolOverflowStats.ReasonCount("outage", 2L))));

        var view = service.stats(new GatewayOverflowStatsRequest(), "admin-1");

        assertEquals(60, view.windowMinutes);
        assertEquals(7L, view.overflowCount);
        assertEquals(2, view.byReason.size());
        assertEquals("quota_429", view.byReason.get(0).reason);
        assertEquals(5L, view.byReason.get(0).count);
        assertTrue(view.lastOverflowAt.contains("T"), view.lastOverflowAt);
        assertTrue(view.overflowEnabled);
        assertEquals("CLOSED", view.circuitBreaker.state);
        assertEquals(3, view.circuitBreaker.threshold);
    }

    @Test
    void statsReportNoOverflowWithoutNulls() {
        stubAdmin();
        when(routingPolicyService.get()).thenReturn(policy(false));
        when(traceStore.crossPoolOverflowStats(any(), any())).thenReturn(new CrossPoolOverflowStats(0L, null, List.of()));

        var view = service.stats(null, "admin-1");

        assertEquals(0L, view.overflowCount);
        assertTrue(view.byReason.isEmpty());
        assertNull(view.lastOverflowAt);
        assertFalse(view.overflowEnabled);
    }

    @Test
    void statsClampTheWindowToOneDay() {
        stubAdmin();
        when(routingPolicyService.get()).thenReturn(policy(true));
        when(traceStore.crossPoolOverflowStats(any(), any())).thenReturn(new CrossPoolOverflowStats(0L, null, List.of()));
        var request = new GatewayOverflowStatsRequest();
        request.windowMinutes = 100_000;

        assertEquals(24 * 60, service.stats(request, "admin-1").windowMinutes);
    }

    @Test
    void statsRejectANonPositiveWindow() {
        stubAdmin();
        var request = new GatewayOverflowStatsRequest();
        request.windowMinutes = 0;

        assertThrows(BadRequestException.class, () -> service.stats(request, "admin-1"));
    }

    @Test
    void statsRequireAnAdministrator() {
        when(userStore.get("user-1")).thenReturn(Optional.of(new User()));

        assertThrows(ForbiddenException.class, () -> service.stats(new GatewayOverflowStatsRequest(), "user-1"));
    }

    @Test
    void disableOverflowTurnsOffOnlyTheExternalPlaneAndKeepsEverythingElse() {
        stubAdmin();
        var before = policy(true);
        when(routingPolicyService.get()).thenReturn(before);
        when(routingPolicyService.get("admin-1")).thenReturn(new GatewayRoutingPolicyView());
        when(routingPolicyService.saveNormalized(any())).thenAnswer(invocation -> invocation.getArgument(0));

        service.disableOverflow("admin-1");

        var saved = org.mockito.ArgumentCaptor.forClass(GatewayRoutingPolicyConfig.class);
        verify(routingPolicyService).saveNormalized(saved.capture());
        var external = saved.getValue().planes.stream()
                .filter(rule -> GatewayRoutingConstants.PLANE_EXTERNAL.equals(rule.plane))
                .findFirst().orElseThrow();
        var agent = saved.getValue().planes.stream()
                .filter(rule -> GatewayRoutingConstants.PLANE_AGENT.equals(rule.plane))
                .findFirst().orElseThrow();
        assertFalse(external.overflowEnabled);
        assertEquals(List.of(GatewayRoutingConstants.POOL_OFFICIAL), external.overflowPools, "pools are retained so re-enabling is one field");
        assertEquals(List.of(GatewayRoutingConstants.POOL_CODING), external.primaryPools);
        assertTrue(saved.getValue().enabled, "the policy itself stays enabled");
        assertEquals(GatewayRoutingConstants.MISSING_MODEL_STRICT, agent.missingModelPolicy);
    }

    @Test
    void disableOverflowIsANoOpWhenAlreadyDisabled() {
        stubAdmin();
        when(routingPolicyService.get()).thenReturn(policy(false));
        when(routingPolicyService.get("admin-1")).thenReturn(new GatewayRoutingPolicyView());

        service.disableOverflow("admin-1");

        verify(routingPolicyService, never()).saveNormalized(any());
    }

    @Test
    void externalOverflowEnabledIsFalseWithoutPools() {
        var policy = policy(true);
        for (var rule : policy.planes) {
            if (GatewayRoutingConstants.PLANE_EXTERNAL.equals(rule.plane)) rule.overflowPools = List.of();
        }
        when(routingPolicyService.get()).thenReturn(policy);

        assertFalse(service.externalOverflowEnabled());
    }

    @Test
    void previousUtcDayStartIsTheStartOfYesterdayInUtc() {
        var now = ZonedDateTime.now(ZoneOffset.UTC);
        var start = GatewayOverflowGuardService.previousUtcDayStart();

        assertEquals(0, start.getHour());
        assertEquals(0, start.getMinute());
        assertEquals(0, start.getSecond());
        assertEquals(ZoneOffset.UTC, start.getOffset());
        assertTrue(start.isBefore(now), start.toString());
        assertFalse(start.plusDays(1).isAfter(now), "the previous UTC day has to be complete");
        assertTrue(start.plusDays(2).isAfter(now), "the window must be the day that just ended, not an older one");
    }
}
