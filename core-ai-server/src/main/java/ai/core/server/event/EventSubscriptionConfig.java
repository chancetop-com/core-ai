package ai.core.server.event;

import java.time.Duration;

/**
 * Runtime configuration and limits for the server event subscription subsystem.
 *
 * @author stephen
 */
public class EventSubscriptionConfig {
    public static final int HARD_MAX_CAUSAL_DEPTH = 8;
    public static final long DEFAULT_TTL_SECONDS = 86_400L;
    public static final long MIN_TTL_SECONDS = 60L;
    public static final long MAX_TTL_SECONDS = 604_800L;

    public boolean subscriptionEnabled = true;
    public boolean dispatchEnabled = true;
    public int eventRetentionDays = 14;
    public int terminalRetentionDays = 7;
    public int deadLetterRetentionDays = 30;
    public int maxCausalDepth = 4;
    public int maxTriggersPerCorrelation = 16;
    public int maxActivePerOwner = 32;
    public int maxActivePerTarget = 32;
    public int maxAttempts = 5;
    public int leaseSeconds = 30;
    public int matchBatch = 100;
    public int dispatchBatch = 50;
    public int staleConsumptionSeconds = 30;

    public int effectiveMaxCausalDepth() {
        return Math.max(1, Math.min(maxCausalDepth, HARD_MAX_CAUSAL_DEPTH));
    }

    public long maxAllowedTtlByRetentionSeconds() {
        long days = Math.max(1, eventRetentionDays - 1);
        return Duration.ofDays(days).toSeconds();
    }
}
