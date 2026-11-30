package ai.core.server.replay.domain;

/**
 * Status of a single replay sample (one execution of a variant request).
 *
 * @author stephen
 */
public enum ReplaySampleStatus {
    RUNNING,
    COMPLETED,
    ERROR,
    CANCELLED
}
