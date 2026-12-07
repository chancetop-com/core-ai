package ai.core.server.gateway;

import ai.core.api.server.gateway.GatewayRoutingConstants;
import ai.core.server.domain.GatewayRoutingPolicyConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Duration;
import java.util.function.LongSupplier;

/**
 * Runtime circuit breaker for external-to-official pool overflow.
 * <p>
 * Counts consecutive quota-class failures on {@code crossPoolOverflow == true} attempts only.
 * Primary-pool failures and AGENT-plane attempts never affect this breaker. Once open, planning
 * excludes overflow candidates until the cooldown elapses and a single half-open probe succeeds.
 *
 * @author stephen
 */
public class GatewayOverflowCircuitBreaker {
    private static final Logger LOGGER = LoggerFactory.getLogger(GatewayOverflowCircuitBreaker.class);

    private final Object lock = new Object();
    private final LongSupplier nanoTime;
    private State state = State.CLOSED;
    private int consecutiveQuotaFailures;
    private long openUntilNanos;
    private boolean probeInFlight;

    public GatewayOverflowCircuitBreaker() {
        this(System::nanoTime);
    }

    GatewayOverflowCircuitBreaker(LongSupplier nanoTime) {
        this.nanoTime = nanoTime;
    }

    OverflowLease acquireLease() {
        synchronized (lock) {
            if (state == State.CLOSED) {
                return new OverflowLease(true, false);
            }
            if (state == State.OPEN) {
                var now = nanoTime.getAsLong();
                if (now - openUntilNanos < 0) {
                    return new OverflowLease(false, false);
                }
                state = State.HALF_OPEN;
                probeInFlight = true;
                return new OverflowLease(true, true);
            }
            // HALF_OPEN: allow at most one in-flight probe at a time
            if (probeInFlight) {
                return new OverflowLease(false, false);
            }
            probeInFlight = true;
            return new OverflowLease(true, true);
        }
    }

    void recordOverflowSuccess(OverflowLease lease) {
        synchronized (lock) {
            var previous = state;
            consecutiveQuotaFailures = 0;
            openUntilNanos = 0L;
            probeInFlight = false;
            state = State.CLOSED;
            if (lease != null) lease.settled = true;
            if (previous != State.CLOSED) {
                LOGGER.warn("gateway overflow circuit breaker closed after overflow request succeeded, previousState={}", previous);
            }
        }
    }

    void recordOverflowSuccess() {
        recordOverflowSuccess(null);
    }

    /**
     * Records a quota-class failure on an overflow attempt.
     *
     * @return true when this failure is the one that opened the breaker, so the caller can alert once
     * instead of on every subsequent failure
     */
    boolean recordOverflowQuotaFailure(OverflowLease lease, GatewayRoutingPolicyConfig policy) {
        synchronized (lock) {
            var threshold = threshold(policy);
            var openMinutes = openMinutes(policy);
            var now = nanoTime.getAsLong();
            if (lease != null) lease.settled = true;

            if (state == State.HALF_OPEN) {
                state = State.OPEN;
                probeInFlight = false;
                openUntilNanos = now + Duration.ofMinutes(openMinutes).toNanos();
                LOGGER.warn("gateway overflow circuit breaker re-opened after half-open probe quota failure, openMinutes={}", openMinutes);
                return true;
            }

            consecutiveQuotaFailures++;
            if (consecutiveQuotaFailures >= threshold) {
                var alreadyOpen = state == State.OPEN;
                state = State.OPEN;
                probeInFlight = false;
                openUntilNanos = now + Duration.ofMinutes(openMinutes).toNanos();
                if (!alreadyOpen) {
                    LOGGER.warn("gateway overflow circuit breaker opened, consecutiveQuotaFailures={}, threshold={}, openMinutes={}",
                            consecutiveQuotaFailures, threshold, openMinutes);
                    return true;
                }
            }
            return false;
        }
    }

    boolean recordOverflowQuotaFailure(GatewayRoutingPolicyConfig policy) {
        return recordOverflowQuotaFailure(null, policy);
    }

    void releaseLease(OverflowLease lease) {
        synchronized (lock) {
            if (lease == null || !lease.probe || lease.settled) return;
            // the probe request completed without executing an overflow attempt (e.g. primary recovered),
            // or failed with a non-quota error: free the half-open slot so a future overflow attempt can probe
            probeInFlight = false;
        }
    }

    boolean isOpen() {
        synchronized (lock) {
            if (state == State.OPEN) {
                var now = nanoTime.getAsLong();
                return now - openUntilNanos < 0;
            }
            return state == State.HALF_OPEN && probeInFlight;
        }
    }

    /** Snapshot for the admin API: current state plus the thresholds that produced it. */
    Snapshot snapshot(GatewayRoutingPolicyConfig policy) {
        synchronized (lock) {
            // an OPEN state whose window already elapsed reads as HALF_OPEN: the next lease will probe
            var effective = state == State.OPEN && nanoTime.getAsLong() - openUntilNanos >= 0 ? State.HALF_OPEN : state;
            return new Snapshot(effective.name(), consecutiveQuotaFailures, threshold(policy), openMinutes(policy));
        }
    }

    State state() {
        synchronized (lock) {
            return state;
        }
    }

    int consecutiveQuotaFailures() {
        synchronized (lock) {
            return consecutiveQuotaFailures;
        }
    }

    private int threshold(GatewayRoutingPolicyConfig policy) {
        if (policy != null && policy.overflowCircuitBreaker != null
                && policy.overflowCircuitBreaker.consecutiveQuotaFailures != null
                && policy.overflowCircuitBreaker.consecutiveQuotaFailures > 0) {
            return policy.overflowCircuitBreaker.consecutiveQuotaFailures;
        }
        return GatewayRoutingConstants.DEFAULT_CONSECUTIVE_QUOTA_FAILURES;
    }

    private int openMinutes(GatewayRoutingPolicyConfig policy) {
        if (policy != null && policy.overflowCircuitBreaker != null
                && policy.overflowCircuitBreaker.openMinutes != null
                && policy.overflowCircuitBreaker.openMinutes > 0) {
            return policy.overflowCircuitBreaker.openMinutes;
        }
        return GatewayRoutingConstants.DEFAULT_OPEN_MINUTES;
    }

    enum State {
        CLOSED,
        OPEN,
        HALF_OPEN
    }

    record Snapshot(String state, int consecutiveQuotaFailures, int threshold, int openMinutes) {
    }

    static final class OverflowLease {
        private final boolean allowed;
        private final boolean probe;
        private boolean settled;

        private OverflowLease(boolean allowed, boolean probe) {
            this.allowed = allowed;
            this.probe = probe;
        }

        boolean allowed() {
            return allowed;
        }

        boolean probe() {
            return probe;
        }
    }
}
