package ai.core.server.gateway;

import ai.core.server.domain.GatewayOverflowCircuitBreakerConfig;
import ai.core.server.domain.GatewayRoutingPolicyConfig;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GatewayOverflowCircuitBreakerTest {
    @Test
    void opensAfterConsecutiveQuotaFailuresAndResetsOnSuccess() {
        var clock = new AtomicLong(1_000_000L);
        var breaker = new GatewayOverflowCircuitBreaker(clock::get);
        var policy = policy(3, 2);

        breaker.recordOverflowQuotaFailure(policy);
        breaker.recordOverflowQuotaFailure(policy);
        assertEquals(2, breaker.consecutiveQuotaFailures());
        assertFalse(breaker.isOpen());

        // A success resets the consecutive counter before the threshold is reached
        breaker.recordOverflowSuccess();
        assertEquals(0, breaker.consecutiveQuotaFailures());
        assertFalse(breaker.isOpen());

        // Three consecutive quota failures open the breaker
        breaker.recordOverflowQuotaFailure(policy);
        breaker.recordOverflowQuotaFailure(policy);
        assertFalse(breaker.isOpen());
        breaker.recordOverflowQuotaFailure(policy);
        assertTrue(breaker.isOpen());
        assertEquals(GatewayOverflowCircuitBreaker.State.OPEN, breaker.state());
        assertFalse(breaker.acquireLease().allowed());
    }

    @Test
    void allowsSingleHalfOpenProbeAfterCooldownAndClosesOnSuccessOrReopensOnQuotaFailure() {
        var clock = new AtomicLong(0L);
        var breaker = new GatewayOverflowCircuitBreaker(clock::get);
        var policy = policy(2, 2);

        breaker.recordOverflowQuotaFailure(policy);
        breaker.recordOverflowQuotaFailure(policy);
        assertTrue(breaker.isOpen());

        // Still open before openMinutes elapse
        clock.addAndGet(Duration.ofSeconds(119).toNanos());
        assertTrue(breaker.isOpen());
        assertFalse(breaker.acquireLease().allowed());

        // Cooldown elapsed: admit exactly one half-open probe
        clock.addAndGet(Duration.ofSeconds(1).toNanos());
        var probe = breaker.acquireLease();
        assertTrue(probe.allowed());
        assertTrue(probe.probe());
        assertEquals(GatewayOverflowCircuitBreaker.State.HALF_OPEN, breaker.state());
        // Concurrent request while probe is in flight must not overflow
        assertFalse(breaker.acquireLease().allowed());

        // Unused probe (e.g. primary recovered) releases the slot cleanly
        breaker.releaseLease(probe);
        var secondProbe = breaker.acquireLease();
        assertTrue(secondProbe.allowed());
        assertTrue(secondProbe.probe());

        // Probe quota failure re-opens the breaker for another openMinutes
        breaker.recordOverflowQuotaFailure(secondProbe, policy);
        assertTrue(breaker.isOpen());
        assertEquals(GatewayOverflowCircuitBreaker.State.OPEN, breaker.state());
        assertFalse(breaker.acquireLease().allowed());

        // After another openMinutes, probe succeeds and closes the breaker
        clock.addAndGet(Duration.ofMinutes(2).toNanos());
        var recoveryProbe = breaker.acquireLease();
        assertTrue(recoveryProbe.allowed());
        breaker.recordOverflowSuccess(recoveryProbe);
        assertFalse(breaker.isOpen());
        assertEquals(GatewayOverflowCircuitBreaker.State.CLOSED, breaker.state());
        assertEquals(0, breaker.consecutiveQuotaFailures());
    }

    @Test
    void usesDefaultThresholdsWhenPolicyConfigIsMissing() {
        var clock = new AtomicLong(0L);
        var breaker = new GatewayOverflowCircuitBreaker(clock::get);

        breaker.recordOverflowQuotaFailure(null);
        breaker.recordOverflowQuotaFailure(null);
        assertFalse(breaker.isOpen());
        breaker.recordOverflowQuotaFailure(null);
        assertTrue(breaker.isOpen());

        clock.addAndGet(Duration.ofMinutes(2).toNanos());
        assertFalse(breaker.isOpen());
    }

    @Test
    void reportsTheFailureThatOpenedTheBreakerOnlyOnce() {
        var clock = new AtomicLong(0L);
        var breaker = new GatewayOverflowCircuitBreaker(clock::get);
        var policy = policy(2, 2);

        assertFalse(breaker.recordOverflowQuotaFailure(policy));
        assertTrue(breaker.recordOverflowQuotaFailure(policy), "the threshold failure opens the breaker");
        assertFalse(breaker.recordOverflowQuotaFailure(policy), "an already open breaker is not a new transition");
    }

    @Test
    void reportsReopeningAfterAHalfOpenProbeFails() {
        var clock = new AtomicLong(0L);
        var breaker = new GatewayOverflowCircuitBreaker(clock::get);
        var policy = policy(1, 2);

        assertTrue(breaker.recordOverflowQuotaFailure(policy));
        clock.addAndGet(Duration.ofMinutes(2).toNanos());
        var probe = breaker.acquireLease();
        assertTrue(probe.probe());

        assertTrue(breaker.recordOverflowQuotaFailure(probe, policy), "a failed probe re-opens the breaker");
    }

    @Test
    void snapshotReportsEffectiveStateAndConfiguredThresholds() {
        var clock = new AtomicLong(0L);
        var breaker = new GatewayOverflowCircuitBreaker(clock::get);
        var policy = policy(3, 2);

        var closed = breaker.snapshot(policy);
        assertEquals("CLOSED", closed.state());
        assertEquals(0, closed.consecutiveQuotaFailures());
        assertEquals(3, closed.threshold());
        assertEquals(2, closed.openMinutes());

        breaker.recordOverflowQuotaFailure(policy);
        breaker.recordOverflowQuotaFailure(policy);
        breaker.recordOverflowQuotaFailure(policy);
        assertEquals("OPEN", breaker.snapshot(policy).state());
        assertEquals(3, breaker.snapshot(policy).consecutiveQuotaFailures());

        // once the open window elapsed the next lease probes, so the snapshot must not keep reporting OPEN
        clock.addAndGet(Duration.ofMinutes(2).toNanos());
        assertEquals("HALF_OPEN", breaker.snapshot(policy).state());
    }

    private GatewayRoutingPolicyConfig policy(int consecutiveQuotaFailures, int openMinutes) {
        var policy = GatewayRoutingPolicyService.defaultPolicyConfig();
        policy.enabled = Boolean.TRUE;
        var breaker = new GatewayOverflowCircuitBreakerConfig();
        breaker.consecutiveQuotaFailures = consecutiveQuotaFailures;
        breaker.openMinutes = openMinutes;
        policy.overflowCircuitBreaker = breaker;
        return policy;
    }
}
