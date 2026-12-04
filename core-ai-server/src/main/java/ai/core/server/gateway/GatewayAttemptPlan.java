package ai.core.server.gateway;

import java.util.List;

/**
 * Ordered execution plan produced by {@link GatewayAttemptPlanner} for a single gateway request.
 *
 * @author stephen
 */
public record GatewayAttemptPlan(
        GatewayTrafficPlane plane,
        List<String> primaryPools,
        List<PlannedAttempt> attempts,
        List<PlannedAttempt> overflowAttempts,
        List<PlannedAttempt> orderedAttempts,
        boolean policyActive,
        String overflowReason) {
}
