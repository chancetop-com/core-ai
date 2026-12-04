package ai.core.server.gateway;

import ai.core.server.domain.GatewayModelConfig;
import ai.core.server.domain.GatewayProviderConfig;

/**
 * A single resolved upstream candidate produced by {@link GatewayAttemptPlanner}.
 *
 * @author stephen
 */
public record PlannedAttempt(
        GatewayProviderConfig provider,
        String modelId,
        String upstreamModel,
        GatewayModelConfig modelConfig,
        String pool,
        boolean crossPoolOverflow,
        AttemptStage stage) {
}
