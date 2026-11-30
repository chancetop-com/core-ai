package ai.core.server.replay.domain;

/**
 * Aggregate status of a replay run, derived from its samples.
 * All samples cancelled collapses to CANCELLED (never PARTIAL).
 *
 * @author stephen
 */
public enum ReplayRunStatus {
    RUNNING,
    COMPLETED,
    PARTIAL,
    ERROR,
    CANCELLED
}
