package ai.core.llm.providers;

/**
 * Supplies the bearer token of a connection whose credentials expire and are renewed while the
 * provider is in use. Implementations must be safe for concurrent turns.
 *
 * @author xander
 */
public interface AccessTokenSource {
    /**
     * A token that is valid now, renewed first when necessary.
     *
     * @throws IllegalStateException with a message for the user when there is no usable sign-in
     */
    String current();

    /** A newer token in place of one the endpoint refused, or null when there is none. */
    String replace(String refused);
}
