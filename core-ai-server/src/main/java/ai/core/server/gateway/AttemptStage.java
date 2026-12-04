package ai.core.server.gateway;

/**
 * Stage within a gateway attempt plan indicating why a candidate was selected.
 *
 * @author stephen
 */
public enum AttemptStage {
    LEGACY,
    PRIMARY_POOL,
    IN_POOL_FALLBACK_MODEL,
    CROSS_POOL_OVERFLOW,
    MISSING_MODEL_DIRECT
}
