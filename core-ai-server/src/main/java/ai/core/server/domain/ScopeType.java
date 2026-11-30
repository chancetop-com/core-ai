package ai.core.server.domain;

/**
 * The kind of container that opened a scope frame: ITERATION (map over an array) or LOOP (sequential carry).
 *
 * @author Xander
 */
public enum ScopeType {
    ITERATION,
    LOOP
}
