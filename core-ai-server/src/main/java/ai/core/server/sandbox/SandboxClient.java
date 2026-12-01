package ai.core.server.sandbox;

import ai.core.agent.ExecutionContext;
import ai.core.internal.http.CustomHTTPClientImpl;
import ai.core.sandbox.SandboxBinding;
import ai.core.sandbox.SandboxConstants;
import ai.core.sandbox.SandboxFile;
import ai.core.sandbox.SandboxHealth;
import ai.core.tool.ToolCallResult;
import core.framework.http.ContentType;
import core.framework.http.HTTPClient;
import core.framework.http.HTTPMethod;
import core.framework.http.HTTPRequest;
import core.framework.http.HTTPResponse;
import core.framework.json.JSON;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * @author stephen
 */
public class SandboxClient {
    public static final String JOB_PROTOCOL_HEADER = "X-Job-Protocol";
    public static final String JOB_PROTOCOL_V2 = "2";
    private static final long LEGACY_ASYNC_MAX_TIMEOUT_MS = 600_000L;
    private static final long DEFAULT_LONG_JOB_MAX_TIMEOUT_MS = 7_200_000L;
    private static volatile boolean longJobEnabled = true;
    private static volatile long longJobMaxTimeoutMs = DEFAULT_LONG_JOB_MAX_TIMEOUT_MS;
    private static final Logger LOGGER = LoggerFactory.getLogger(SandboxClient.class);

    public static void configureLongJobPolicy(boolean enabled, long maxTimeoutMs) {
        longJobEnabled = enabled;
        if (maxTimeoutMs > 0) {
            longJobMaxTimeoutMs = maxTimeoutMs;
        }
    }

    private final String baseUrl;
    private final String ip;
    private final int port;
    private final HTTPClient httpClient;
    private final HTTPClient probeClient;
    private final HTTPClient pollClient;
    private final HTTPClient cancelClient;
    private final HttpClient fileClient;

    public SandboxClient(String ip, int port, int timeoutSeconds) {
        this.ip = ip;
        this.port = port;
        this.baseUrl = "http://" + ip + ":" + port;
        var timeoutMs = timeoutSeconds > 0 ? timeoutSeconds * 1000L : SandboxConstants.DEFAULT_TOOL_TIMEOUT_MS;
        this.httpClient = HTTPClient.builder()
                .connectTimeout(Duration.ofSeconds(3))
                .timeout(Duration.ofMillis(timeoutMs))
                .build();
        // the tool timeout above is minutes long; a probe that gates the message path must not inherit it
        this.probeClient = HTTPClient.builder()
                .connectTimeout(Duration.ofSeconds(2))
                .timeout(Duration.ofSeconds(3))
                .build();
        // B-1: dedicated short-timeout HTTP clients for async task polling & cancel so a dead pod
        // never blocks the shared async-tool-task-poll scheduler for 1800s.
        this.pollClient = HTTPClient.builder()
                .connectTimeout(Duration.ofSeconds(2))
                .timeout(Duration.ofSeconds(5))
                .build();
        this.cancelClient = HTTPClient.builder()
                .connectTimeout(Duration.ofSeconds(2))
                .timeout(Duration.ofSeconds(10))
                .build();
        this.fileClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(3))
                .build();
    }

    public void waitForReady(int maxWaitMs) {
        var pollClient = HTTPClient.builder()
                .connectTimeout(Duration.ofSeconds(2))
                .timeout(Duration.ofSeconds(3))
                .build();
        try {
            pollUntilReady(pollClient, maxWaitMs);
        } finally {
            if (pollClient instanceof CustomHTTPClientImpl) {
                ((CustomHTTPClientImpl) pollClient).close();
            }
        }
    }

    private void pollUntilReady(HTTPClient pollClient, int maxWaitMs) {
        var url = baseUrl + "/health";
        var start = System.currentTimeMillis();
        String lastError = null;
        while (System.currentTimeMillis() - start < maxWaitMs) {
            var error = healthCheckOnce(pollClient, url, start);
            if (error == null) return;
            lastError = error;
            try {
                Thread.sleep(500);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
        throw new RuntimeException("sandbox runtime health check timed out after " + maxWaitMs + "ms: url=" + baseUrl
                + (lastError != null ? ", lastError=" + lastError : ""));
    }

    private String healthCheckOnce(HTTPClient pollClient, String url, long start) {
        try {
            var req = new HTTPRequest(HTTPMethod.GET, url);
            var resp = pollClient.execute(req);
            if (resp.statusCode == 200) {
                LOGGER.info("sandbox runtime ready: url={}, elapsed={}ms", baseUrl, System.currentTimeMillis() - start);
                return null;
            }
            LOGGER.warn("sandbox runtime health check failed: url={}, elapsed={}ms, status={}", baseUrl, System.currentTimeMillis() - start, resp.statusCode);
            return "HTTP " + resp.statusCode;
        } catch (Exception e) {
            LOGGER.warn("sandbox runtime health check failed: url={}, elapsed={}ms, error={}", baseUrl, System.currentTimeMillis() - start, e.getMessage());
            return e.getMessage();
        }
    }

    public String getIp() {
        return ip;
    }

    public int getPort() {
        return port;
    }

    public ToolCallResult execute(String toolName, String arguments, ExecutionContext context) {
        var startTime = System.currentTimeMillis();
        try {
            var request = new SandboxRuntimeProtocol.ExecuteRequest();
            request.tool = toolName;
            String effectiveArguments = arguments;
            String clientJobId = null;
            Long requestedTimeoutMs = SandboxResponseParser.extractRequestedTimeoutMs(arguments);
            if (SandboxResponseParser.isAsyncArguments(arguments)) {
                clientJobId = "st-" + UUID.randomUUID();
                request.clientJobId = clientJobId;
                long serverCap = longJobEnabled ? longJobMaxTimeoutMs : LEGACY_ASYNC_MAX_TIMEOUT_MS;
                effectiveArguments = SandboxResponseParser.clampAsyncArgumentsTimeout(arguments, serverCap);
            }
            request.arguments = effectiveArguments;
            var requestJson = JSON.toJSON(request);

            var url = baseUrl + "/execute";
            var req = new HTTPRequest(HTTPMethod.POST, url);
            req.headers.put(JOB_PROTOCOL_HEADER, JOB_PROTOCOL_V2);
            req.body(requestJson, ContentType.APPLICATION_JSON);

            var response = httpClient.execute(req);
            return SandboxResponseParser.parseResponse(baseUrl, response.text(), System.currentTimeMillis() - startTime, true, clientJobId, requestedTimeoutMs);
        } catch (Exception e) {
            LOGGER.error("sandbox runtime request failed: url={}, tool={}", baseUrl, toolName, e);
            throw e;
        }
    }

    public void materializeSkill(String name, String version, byte[] archiveBytes) {
        var url = baseUrl + "/skills/" + name;
        var req = new HTTPRequest(HTTPMethod.POST, url);
        if (version != null) {
            req.headers.put("X-Skill-Version", version);
        }
        req.body(archiveBytes, ContentType.parse("application/zip"));

        HTTPResponse response;
        try {
            response = httpClient.execute(req);
        } catch (Exception e) {
            LOGGER.error("materialize skill request failed: url={}, name={}", url, name, e);
            throw new RuntimeException("failed to materialize skill: " + name, e);
        }

        if (response.statusCode != 200 && response.statusCode != 204) {
            throw new RuntimeException("materialize skill failed: status=" + response.statusCode
                + ", body=" + response.text());
        }
        LOGGER.info("materialized skill to sandbox: name={}, version={}, size={}bytes", name, version, archiveBytes.length);
    }

    /**
     * B-1: Uses dedicated short-timeout {@code pollClient} (2s connect / 5s read). Transport errors and
     * transient 502/503/504/5xx responses MUST return {@code null} (unreachable) so consecutiveMisses handles
     * retries — never a terminal {@code FAILED} result.
     */
    public ToolCallResult pollTask(String taskId) {
        var startTime = System.currentTimeMillis();
        try {
            var url = baseUrl + "/tasks/" + taskId;
            var req = new HTTPRequest(HTTPMethod.GET, url);
            req.headers.put(JOB_PROTOCOL_HEADER, JOB_PROTOCOL_V2);
            var response = pollClient.execute(req);
            var duration = System.currentTimeMillis() - startTime;
            if (response.statusCode == 404) {
                return ToolCallResult.failed("task not found: " + taskId).withDuration(duration);
            }
            if (response.statusCode == 502 || response.statusCode == 503 || response.statusCode == 504
                    || response.statusCode != 200) {
                LOGGER.warn("sandbox task poll transient HTTP {}: url={}, taskId={}", response.statusCode, baseUrl, taskId);
                return null;
            }
            return SandboxResponseParser.parseResponse(baseUrl, response.text(), duration, false, null, null);
        } catch (Exception e) {
            LOGGER.warn("sandbox task poll unreachable: url={}, taskId={}, error={}", baseUrl, taskId, e.getMessage());
            return null;
        }
    }

    public ToolCallResult cancelTask(String taskId) {
        var startTime = System.currentTimeMillis();
        try {
            var url = baseUrl + "/tasks/" + taskId + "/cancel";
            var req = new HTTPRequest(HTTPMethod.POST, url);
            req.headers.put(JOB_PROTOCOL_HEADER, JOB_PROTOCOL_V2);
            var response = cancelClient.execute(req);
            var duration = System.currentTimeMillis() - startTime;
            if (response.statusCode == 404) {
                return ToolCallResult.failed("task not found: " + taskId).withDuration(duration);
            }
            if (response.statusCode == 405) {
                return ToolCallResult.failed("SANDBOX_TASK_CANCEL_UNSUPPORTED: sandbox runtime does not support cancel")
                        .withDuration(duration);
            }
            if (response.statusCode == 502 || response.statusCode == 503 || response.statusCode == 504
                    || response.statusCode != 200) {
                LOGGER.warn("sandbox task cancel transient HTTP {}: url={}, taskId={}", response.statusCode, baseUrl, taskId);
                return null;
            }
            return SandboxResponseParser.parseResponse(baseUrl, response.text(), duration, false, null, null);
        } catch (Exception e) {
            LOGGER.warn("sandbox task cancel unreachable: url={}, taskId={}, error={}", baseUrl, taskId, e.getMessage());
            return null;
        }
    }

    public SandboxFile downloadFile(String path) {
        try {
            var url = baseUrl + "/files/content?path=" + URLEncoder.encode(path, StandardCharsets.UTF_8);
            var req = new HTTPRequest(HTTPMethod.GET, url);
            var response = httpClient.execute(req);
            if (response.statusCode != 200) {
                throw new RuntimeException("sandbox file download failed: status=" + response.statusCode
                        + ", body=" + response.text());
            }

            var tempFile = Files.createTempFile("sandbox-artifact-", ".bin");
            Files.write(tempFile, response.body);
            var fileName = header(response, "X-File-Name");
            if (fileName == null || fileName.isBlank()) {
                var f = Path.of(path).getFileName();
                fileName = f != null ? f.toString() : "unknown";
            }
            var contentType = response.contentType != null ? response.contentType.toString() : header(response, "Content-Type");
            if (contentType == null || contentType.isBlank()) {
                contentType = "application/octet-stream";
            }
            return new SandboxFile(tempFile, fileName, contentType, response.body.length);
        } catch (IOException e) {
            throw new UncheckedIOException("failed to write sandbox file to temp file", e);
        }
    }

    public void uploadFile(String path, byte[] content) {
        var url = baseUrl + "/files/upload?path=" + URLEncoder.encode(path, StandardCharsets.UTF_8);
        var req = new HTTPRequest(HTTPMethod.POST, url);
        req.body(content, ContentType.APPLICATION_OCTET_STREAM);
        var response = httpClient.execute(req);
        if (response.statusCode != 200) {
            throw new RuntimeException("sandbox file upload failed: status=" + response.statusCode
                    + ", body=" + response.text());
        }
        LOGGER.info("uploaded file to sandbox: path={}, size={}bytes", path, content.length);
    }

    /**
     * Streams a local file to the runtime. Attachment staging goes through here: the runtime writes the body
     * straight to disk, so a large upload costs neither side a full copy on the heap.
     */
    public void uploadFile(String path, Path file) {
        var url = baseUrl + "/files/upload?path=" + URLEncoder.encode(path, StandardCharsets.UTF_8);
        try {
            var request = HttpRequest.newBuilder(URI.create(url))
                    .timeout(Duration.ofMinutes(10))
                    .POST(HttpRequest.BodyPublishers.ofFile(file))
                    .build();
            var response = fileClient.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) {
                throw new RuntimeException("sandbox file upload failed: status=" + response.statusCode()
                        + ", body=" + response.body());
            }
            LOGGER.info("uploaded file to sandbox: path={}, size={}bytes", path, Files.size(file));
        } catch (IOException e) {
            throw new UncheckedIOException("failed to stream file to sandbox: " + path, e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new RuntimeException("interrupted while uploading file to sandbox: " + path, e);
        }
    }

    private String header(HTTPResponse response, String name) {
        return response.headers.get(name);
    }

    public void close() {
        closeQuietly(httpClient);
        closeQuietly(probeClient);
        closeQuietly(pollClient);
        closeQuietly(cancelClient);
    }

    private void closeQuietly(HTTPClient client) {
        if (client instanceof CustomHTTPClientImpl custom) {
            custom.close();
        }
    }

    // ---- MCP server management ----

    public String startMcpServer(String id, String command, List<String> args, Map<String, String> env) {
        var request = new SandboxRuntimeProtocol.McpStartRequest();
        request.id = id;
        request.command = command;
        request.args = args != null ? args : List.of();
        request.env = env != null ? env : Map.of();

        var url = baseUrl + "/mcp/start";
        var req = new HTTPRequest(HTTPMethod.POST, url);
        req.body(JSON.toJSON(request), ContentType.APPLICATION_JSON);
        var response = httpClient.execute(req);

        if (response.statusCode != 200) {
            throw new RuntimeException("mcp start failed: status=" + response.statusCode
                + ", body=" + response.text());
        }
        LOGGER.info("started mcp server in sandbox: id={}, command={}", id, command);
        return id;
    }

    public void stopMcpServer(String id) {
        var request = new SandboxRuntimeProtocol.McpStopRequest();
        request.id = id;

        var url = baseUrl + "/mcp/stop";
        var req = new HTTPRequest(HTTPMethod.POST, url);
        req.body(JSON.toJSON(request), ContentType.APPLICATION_JSON);
        var response = httpClient.execute(req);

        if (response.statusCode != 200) {
            throw new RuntimeException("mcp stop failed: status=" + response.statusCode
                + ", body=" + response.text());
        }
        LOGGER.info("stopped mcp server in sandbox: id={}", id);
    }

    public String getMcpEndpoint() {
        return baseUrl + "/mcp";
    }

    public String getBaseUrl() {
        return baseUrl;
    }

    // ---- sandbox hub binding ----

    /**
     * @return true/false as reported by the runtime, or null when the probe could not answer — an
     * unreachable runtime, a non-200 response, or a runtime old enough to predate the flag.
     */
    public Boolean hubBound() {
        var health = health();
        return health != null ? health.bound() : null;
    }

    public SandboxHealth health() {
        try {
            var response = probeClient.execute(new HTTPRequest(HTTPMethod.GET, baseUrl + "/health"));
            if (response.statusCode != 200) {
                LOGGER.warn("sandbox health probe failed: url={}, status={}", baseUrl, response.statusCode);
                return null;
            }
            var h = JSON.fromJSON(SandboxRuntimeProtocol.HealthResponse.class, response.text());
            return new SandboxHealth(
                    h.bound,
                    h.syncMaxTimeoutMs != null ? h.syncMaxTimeoutMs : 600_000L,
                    h.asyncMaxTimeoutMs != null ? h.asyncMaxTimeoutMs : 600_000L,
                    h.asyncDefaultTimeoutMs != null ? h.asyncDefaultTimeoutMs : 120_000L,
                    h.asyncRetentionMs != null ? h.asyncRetentionMs : 1_800_000L,
                    h.maxAsyncTasks != null ? h.maxAsyncTasks : 5,
                    h.runningAsyncTasks != null ? h.runningAsyncTasks : 0,
                    h.tokenExpiresAt != null ? h.tokenExpiresAt : 0L
            );
        } catch (Exception e) {
            LOGGER.warn("sandbox health probe failed: url={}, error={}", baseUrl, e.getMessage());
            return null;
        }
    }

    public void bind(SandboxBinding binding) {
        var request = new SandboxRuntimeProtocol.BindRequest();
        request.serverUrl = binding.serverUrl();
        request.token = binding.token();
        request.sessionId = binding.sessionId();
        request.agentName = binding.agentName();
        request.expiresAt = binding.expiresAt();

        var req = new HTTPRequest(HTTPMethod.POST, baseUrl + "/bind");
        req.body(JSON.toJSON(request), ContentType.APPLICATION_JSON);
        var response = httpClient.execute(req);
        if (response.statusCode == 404 || response.statusCode == 405) {
            throw new UnsupportedOperationException("sandbox runtime does not support /bind: status=" + response.statusCode);
        }
        if (response.statusCode != 200 && response.statusCode != 204) {
            throw new RuntimeException("sandbox hub bind failed: status=" + response.statusCode
                    + ", body=" + response.text());
        }
    }

    public void unbind() {
        var req = new HTTPRequest(HTTPMethod.DELETE, baseUrl + "/bind");
        var response = httpClient.execute(req);
        if (response.statusCode != 200 && response.statusCode != 204 && response.statusCode != 404) {
            throw new RuntimeException("sandbox hub unbind failed: status=" + response.statusCode
                    + ", body=" + response.text());
        }
    }
}
