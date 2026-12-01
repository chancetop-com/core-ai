package ai.core.sandbox;

import ai.core.agent.ExecutionContext;
import ai.core.tool.ToolCallResult;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

/**
 * Standard sandbox abstraction — every sandbox backend implements this interface.
 * <p>
 * The caller (ToolExecutor, CodeExecutor, MCP manager, skill tool, etc.) works against
 * this contract only. Switching the underlying provider (Docker/K8s, E2B, CubeSandbox)
 * is a configuration change with zero caller-side modifications.
 *
 * @author stephen
 */
public interface Sandbox extends AutoCloseable {

    boolean shouldIntercept(String toolName);

    ToolCallResult execute(String toolName, String arguments, ExecutionContext context);

    /**
     * Polls an async task that this sandbox runtime executed. Ids are the runtime's own ids, not the
     * server's namespaced task ids; sandbox implementations that do not support async tasks keep the
     * default.
     */
    default ToolCallResult pollTask(String taskId) {
        throw new UnsupportedOperationException("poll is not supported by " + getClass().getSimpleName());
    }

    /**
     * Cancels a running async task in this sandbox runtime. Ids are the runtime's own ids, not the
     * server's namespaced task ids.
     */
    default ToolCallResult cancelTask(String taskId) {
        throw new UnsupportedOperationException("cancel is not supported by " + getClass().getSimpleName());
    }

    SandboxStatus getStatus();

    String getId();

    /** Returns the human-readable hostname of this sandbox (e.g. pod name, container id). */
    String hostname();

    /** Materialize a skill archive into the sandbox filesystem. */
    void materializeSkill(String name, String version, byte[] tarBytes);

    /** Download a file from the sandbox filesystem. */
    SandboxFile downloadFile(String path);

    /** Upload file content to the sandbox at the specified path. */
    void uploadFile(String path, byte[] content);

    /**
     * Upload a local file without materializing it on the heap; providers that can stream should override
     * this, the default keeps byte[]-only implementations working for small content.
     */
    default void uploadFile(String path, Path file) {
        try {
            uploadFile(path, Files.readAllBytes(file));
        } catch (IOException e) {
            throw new UncheckedIOException("failed to read file for sandbox upload: " + path, e);
        }
    }

    String ip();

    int port();

    String image();

    // ---- MCP server lifecycle (started inside the sandbox, bridged through the runtime) ----

    /** Start an MCP server process inside the sandbox. The returned id can be used to
     *  construct the bridge endpoint via {@link #getMcpEndpoint()} with header {@code X-Mcp-Server-Id}. */
    String startMcpServer(String id, String command, List<String> args, Map<String, String> env, int timeoutSeconds);

    /** Stop an MCP server process previously started via {@link #startMcpServer}. */
    void stopMcpServer(String id);

    /** Returns the base endpoint for the runtime's MCP JSON-RPC bridge, e.g. {@code http://ip:port/mcp}. */
    String getMcpEndpoint();

    // ---- Sandbox hub binding (session identity handed to the runtime, memory only) ----

    /** Hands the session's hub identity to the sandbox runtime, enabling its loopback hub proxy. */
    void bind(SandboxBinding binding);

    /** Clears a previous {@link #bind}; called when the session lets go of the sandbox. */
    void unbind();

    /**
     * Whether the runtime still holds the identity handed to it by {@link #bind}, or null when it cannot
     * answer: a runtime predating the endpoint, or a sandbox that is not materialized yet. The binding
     * lives in the runtime's process memory only, so a restarted runtime comes back unbound while the
     * server still holds a perfectly valid token — this is the only way to notice.
     */
    default Boolean hubBound() {
        return null;
    }

    /** Returns runtime capability and token expiry snapshot from {@code /health}, or null when unavailable. */
    default SandboxHealth health() {
        return null;
    }

    @Override
    void close();
}
