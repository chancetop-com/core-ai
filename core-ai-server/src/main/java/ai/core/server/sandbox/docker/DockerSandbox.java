package ai.core.server.sandbox.docker;

import ai.core.agent.ExecutionContext;
import ai.core.sandbox.Sandbox;
import ai.core.sandbox.SandboxBinding;
import ai.core.sandbox.SandboxConstants;
import ai.core.sandbox.SandboxFile;
import ai.core.sandbox.SandboxHealth;
import ai.core.sandbox.SandboxStatus;
import ai.core.server.sandbox.SandboxClient;
import ai.core.tool.ToolCallResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * @author stephen
 */
public class DockerSandbox implements Sandbox {
    private static final Logger LOGGER = LoggerFactory.getLogger(DockerSandbox.class);

    private final String containerId;
    private final String image;
    private final SandboxClient runtimeClient;
    private volatile SandboxStatus status = SandboxStatus.READY;
    private final Instant createdAt;

    public DockerSandbox(String containerId, String hostAndPort, int timeoutSeconds) {
        this(containerId, hostAndPort, timeoutSeconds, null);
    }

    public DockerSandbox(String containerId, String hostAndPort, int timeoutSeconds, String image) {
        this.containerId = containerId;
        this.image = image;
        var parts = hostAndPort.split(":");
        // Use per-request timeout for HTTP calls, not the sandbox container TTL
        this.runtimeClient = new SandboxClient(parts[0], Integer.parseInt(parts[1]), SandboxConstants.REQUEST_TIMEOUT_SECONDS);
        this.createdAt = Instant.now();
    }

    public void waitForReady() {
        runtimeClient.waitForReady(SandboxConstants.DEFAULT_HEALTH_CHECK_TIMEOUT_SECONDS * 1000);
    }

    @Override
    public boolean shouldIntercept(String toolName) {
        return SandboxConstants.INTERCEPTED_TOOLS.contains(toolName);
    }

    @Override
    public ToolCallResult execute(String toolName, String arguments, ExecutionContext context) {
        try {
            return runtimeClient.execute(toolName, arguments, context);
        } catch (Exception e) {
            LOGGER.error("sandbox execution failed: container={}, tool={}", containerId, toolName, e);
            if (isConnectionError(e)) {
                status = SandboxStatus.ERROR;
            }
            return ToolCallResult.hardFailed("Sandbox execution failed: " + e.getMessage(), e)
                    .withStats("error", "sandbox_error");
        }
    }

    @Override
    public ToolCallResult pollTask(String taskId) {
        return runtimeClient.pollTask(taskId);
    }

    @Override
    public ToolCallResult cancelTask(String taskId) {
        return runtimeClient.cancelTask(taskId);
    }

    @Override
    public void materializeSkill(String name, String version, byte[] tarBytes) {
        runtimeClient.materializeSkill(name, version, tarBytes);
    }

    @Override
    public SandboxFile downloadFile(String path) {
        return runtimeClient.downloadFile(path);
    }

    @Override
    public void uploadFile(String path, byte[] content) {
        runtimeClient.uploadFile(path, content);
    }

    @Override
    public void uploadFile(String path, Path file) {
        runtimeClient.uploadFile(path, file);
    }

    @Override
    public SandboxStatus getStatus() {
        return status;
    }

    @Override
    public String getId() {
        return containerId;
    }

    @Override
    public String ip() {
        return runtimeClient.getIp();
    }

    @Override
    public int port() {
        return runtimeClient.getPort();
    }

    @Override
    public String image() {
        return image;
    }

    @Override
    public String hostname() {
        return containerId;
    }

    @Override
    public String startMcpServer(String id, String command, List<String> args, Map<String, String> env, int timeoutSeconds) {
        var client = new SandboxClient(runtimeClient.getIp(), runtimeClient.getPort(), timeoutSeconds);
        try {
            return client.startMcpServer(id, command, args, env);
        } finally {
            client.close();
        }
    }

    @Override
    public void stopMcpServer(String id) {
        runtimeClient.stopMcpServer(id);
    }

    @Override
    public String getMcpEndpoint() {
        return runtimeClient.getMcpEndpoint();
    }

    @Override
    public void bind(SandboxBinding binding) {
        runtimeClient.bind(binding);
    }

    @Override
    public void unbind() {
        runtimeClient.unbind();
    }

    @Override
    public Boolean hubBound() {
        return runtimeClient.hubBound();
    }

    @Override
    public SandboxHealth health() {
        return runtimeClient.health();
    }

    @Override
    public void close() {
        status = SandboxStatus.TERMINATED;
        runtimeClient.close();
    }

    public Instant createdAt() {
        return createdAt;
    }

    public String getContainerIp() {
        return runtimeClient.getIp();
    }

    private boolean isConnectionError(Throwable throwable) {
        var current = throwable;
        while (current != null) {
            if (current instanceof java.net.SocketException) return true;
            if (current instanceof java.net.SocketTimeoutException) {
                var message = current.getMessage();
                if (message != null && message.contains("Connect timed out")) return true;
            }
            current = current.getCause();
        }
        return false;
    }
}
