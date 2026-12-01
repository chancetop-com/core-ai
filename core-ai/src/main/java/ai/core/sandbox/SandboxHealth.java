package ai.core.sandbox;

/**
 * Capability and binding snapshot reported by the sandbox runtime's {@code /health} endpoint.
 *
 * @author stephen
 */
public record SandboxHealth(
        Boolean bound,
        long syncMaxTimeoutMs,
        long asyncMaxTimeoutMs,
        long asyncDefaultTimeoutMs,
        long asyncRetentionMs,
        int maxAsyncTasks,
        int runningAsyncTasks,
        long tokenExpiresAtEpochSeconds
) {
}
