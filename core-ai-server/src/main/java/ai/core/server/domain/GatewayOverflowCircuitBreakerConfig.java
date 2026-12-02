package ai.core.server.domain;

/**
 * Circuit-breaker thresholds for external-to-official pool overflow.
 *
 * @author stephen
 */
public class GatewayOverflowCircuitBreakerConfig {
    public Integer consecutiveQuotaFailures;

    public Integer openMinutes;
}
