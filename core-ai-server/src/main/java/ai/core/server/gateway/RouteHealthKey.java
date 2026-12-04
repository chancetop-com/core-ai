package ai.core.server.gateway;

/**
 * Cooldown key scoped to both provider and logical model so a failing pool cannot cool down another pool.
 *
 * @author stephen
 */
record RouteHealthKey(String providerId, String modelId) {
}
