package ai.core.server.sandbox.admin;

import ai.core.utils.JsonUtil;
import com.fasterxml.jackson.databind.JsonNode;
import core.framework.http.HTTPClient;
import core.framework.http.HTTPMethod;
import core.framework.http.HTTPRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.time.Duration;

/**
 * @author xander
 */
public class SandboxHealthProbe {
    private static final Logger LOGGER = LoggerFactory.getLogger(SandboxHealthProbe.class);

    private final HTTPClient httpClient;
    private final HTTPClient fastHttpClient;

    public SandboxHealthProbe() {
        this.httpClient = HTTPClient.builder()
                .connectTimeout(Duration.ofSeconds(2))
                .timeout(Duration.ofSeconds(3))
                .build();
        this.fastHttpClient = HTTPClient.builder()
                .connectTimeout(Duration.ofMillis(800))
                .timeout(Duration.ofMillis(1000))
                .build();
    }

    public RuntimeHealthSnapshot probe(String ip, int port) {
        return doProbe(httpClient, ip, port);
    }

    public RuntimeHealthSnapshot probeFast(String ip, int port) {
        return doProbe(fastHttpClient, ip, port);
    }

    private RuntimeHealthSnapshot doProbe(HTTPClient client, String ip, int port) {
        if (ip == null || ip.isBlank() || port <= 0) return null;
        try {
            var req = new HTTPRequest(HTTPMethod.GET, "http://" + ip + ":" + port + "/health");
            var resp = client.execute(req);
            if (resp.statusCode != 200) return null;
            var root = JsonUtil.OBJECT_MAPPER.readTree(resp.text());
            return new RuntimeHealthSnapshot(
                    textField(root, "runtime_version"),
                    boolField(root, "bound"),
                    intField(root, "running_async_tasks"),
                    intField(root, "max_async_tasks"),
                    longField(root, "memory_usage_bytes"),
                    longField(root, "memory_limit_bytes"),
                    longField(root, "oom_kill_count"),
                    longField(root, "workspace_avail_bytes"),
                    longField(root, "tmp_avail_bytes"),
                    longField(root, "uptime_seconds"));
        } catch (RuntimeException | IOException e) {
            LOGGER.debug("sandbox runtime health probe failed: ip={}, port={}, error={}", ip, port, e.getMessage());
            return null;
        }
    }

    private String textField(JsonNode root, String name) {
        var node = root.get(name);
        return node != null && node.isTextual() ? node.asText() : null;
    }

    private Boolean boolField(JsonNode root, String name) {
        var node = root.get(name);
        return node != null && node.isBoolean() ? node.asBoolean() : null;
    }

    private Integer intField(JsonNode root, String name) {
        var node = root.get(name);
        return node != null && node.isNumber() ? node.asInt() : null;
    }

    private Long longField(JsonNode root, String name) {
        var node = root.get(name);
        return node != null && node.isNumber() ? node.asLong() : null;
    }

    public record RuntimeHealthSnapshot(
            String runtimeVersion,
            Boolean bound,
            Integer runningAsyncTasks,
            Integer maxAsyncTasks,
            Long memoryUsageBytes,
            Long memoryLimitBytes,
            Long oomKillCount,
            Long workspaceAvailBytes,
            Long tmpAvailBytes,
            Long uptimeSeconds
    ) {
    }
}
