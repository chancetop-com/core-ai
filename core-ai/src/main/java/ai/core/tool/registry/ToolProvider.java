package ai.core.tool.registry;

import ai.core.tool.ToolCall;

import java.util.Map;

/**
 * A source of tools. Each implementation represents one origin —
 * built-in constants, MCP servers, API definitions, plugins, etc.
 * <p>
 * Providers are registered with the {@link ToolRegistry} in priority order.
 * When two providers supply a tool with the same name, the higher-priority
 * (lower number) provider's tool takes precedence.
 * <p>
 * Each provider declares a {@link RefreshPolicy} that controls how often
 * {@link #provide()} is called:
 * <ul>
 *   <li>{@link RefreshPolicy#EVERY_TURN EVERY_TURN} — call every time tools are materialized (default)</li>
 *   <li>{@link RefreshPolicy#ONCE ONCE} — call once, cache forever</li>
 *   <li>{@link RefreshPolicy#MANUAL MANUAL} — cache until explicitly invalidated</li>
 *   <li>{@link RefreshPolicy#ONCE_NON_EMPTY ONCE_NON_EMPTY} — cache the first non-empty result</li>
 * </ul>
 *
 * @author Lim Chen
 */
public interface ToolProvider {
    String BUILTIN_ALL = "builtin-all";
    String BUILTIN_PLANNING = "builtin-planning";
    String BUILTIN_FILES = "builtin-files";
    String BUILTIN_FILE_OPERATIONS = "builtin-file-operations";
    String BUILTIN_FILE_READ_ONLY = "builtin-file-read-only";
    String BUILTIN_MULTIMODAL = "builtin-multimodal";
    String BUILTIN_WEB = "builtin-web";
    String BUILTIN_BASH = "builtin-bash";
    String BUILTIN_CODE_EXECUTION = "builtin-code-execution";
    String BUILTIN_GITHUB = "builtin-github";
    String BUILTIN_MEDIA_GENERATION = "builtin-media-generation";
    String BUILTIN_DECISION = "builtin-decision";
    String BUILTIN_EVENTS = "builtin-events";

    String BUILTIN = "builtin";
    String USER = "user-provided";
    String API_TOOLS = "api-tools";
    String DYNAMIC = "dynamic";
    String DATASET = "dataset";
    String SANDBOX = "sandbox";

    String id();

    default int priority() {
        return 100;
    }

    Map<String, ToolCall> provide();

    /**
     * Controls caching behaviour during {@link ToolRegistry#materialize()}.
     * <ul>
     *   <li>{@code EVERY_TURN} — {@code provide()} is invoked on every materialization.</li>
     *   <li>{@code ONCE} — the result of the first {@code provide()} call is cached indefinitely.</li>
     *   <li>{@code MANUAL} — cached until {@link ToolRegistry#invalidateCache(String)} is called.</li>
     *   <li>{@code ONCE_NON_EMPTY} — the first non-empty result is cached until it is explicitly
     *       invalidated; while {@code provide()} returns nothing it is retried on the next
     *       materialization. Used by sandbox-hosted MCP servers, which may still be starting when
     *       the session's registry is first materialized.</li>
     * </ul>
     */
    enum RefreshPolicy {
        EVERY_TURN,
        ONCE,
        MANUAL,
        ONCE_NON_EMPTY
    }

    default RefreshPolicy refreshPolicy() {
        return RefreshPolicy.EVERY_TURN;
    }

    default boolean inheritInSubagent() {
        return true;
    }
}
