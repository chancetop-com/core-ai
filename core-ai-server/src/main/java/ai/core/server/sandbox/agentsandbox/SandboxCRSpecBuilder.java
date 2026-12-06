package ai.core.server.sandbox.agentsandbox;

import ai.core.sandbox.SandboxConfig;
import ai.core.sandbox.SandboxConstants;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * @author stephen
 */
public class SandboxCRSpecBuilder {
    private static final String API_GROUP = "agents.x-k8s.io";
    private static final int RUNTIME_PORT = 8080;

    private final SandboxConfig config;
    private final String sessionId;
    private final String userId;
    private final int lifetimeSeconds;
    private final String sandboxName;
    private final SandboxPodPlacement placement;
    private final AgentSandboxApiVersion apiVersion;

    @SuppressFBWarnings("ITU_INAPPROPRIATE_TOSTRING_USE")
    public SandboxCRSpecBuilder(SandboxConfig config, String sessionId, String userId, int lifetimeSeconds, SandboxPodPlacement placement) {
        this(config, sessionId, userId, lifetimeSeconds, placement, AgentSandboxApiVersion.V1_ALPHA1);
    }

    @SuppressFBWarnings("ITU_INAPPROPRIATE_TOSTRING_USE")
    public SandboxCRSpecBuilder(SandboxConfig config, String sessionId, String userId, int lifetimeSeconds,
                                SandboxPodPlacement placement, AgentSandboxApiVersion apiVersion) {
        this.config = config;
        this.sessionId = sessionId;
        this.userId = userId;
        this.lifetimeSeconds = lifetimeSeconds;
        this.placement = placement == null ? SandboxPodPlacement.NONE : placement;
        this.apiVersion = apiVersion == null ? AgentSandboxApiVersion.V1_ALPHA1 : apiVersion;
        var suffix = UUID.randomUUID().toString().substring(0, 8);
        this.sandboxName = "core-ai-sandbox-" + suffix;
    }

    public String sandboxName() {
        return sandboxName;
    }

    public Map<String, Object> build() {
        var cr = new LinkedHashMap<String, Object>();
        cr.put("apiVersion", API_GROUP + "/" + apiVersion.value);
        cr.put("kind", "Sandbox");
        cr.put("metadata", buildMetadata());
        cr.put("spec", buildSpec());
        return cr;
    }

    private Map<String, Object> buildMetadata() {
        var metadata = new LinkedHashMap<String, Object>();
        metadata.put("name", sandboxName);
        metadata.put("labels", buildLabels());
        return metadata;
    }

    private Map<String, String> buildLabels() {
        var labels = new LinkedHashMap<String, String>();
        labels.put("app.kubernetes.io/managed-by", "core-ai");
        labels.put("core-ai/component", "sandbox");
        labels.put("core-ai/sandbox-mode", "direct");
        labels.put("core-ai/session-id", sanitizeLabel(sessionId != null ? sessionId : "unknown"));
        labels.put("core-ai/user-id", sanitizeLabel(userId != null ? userId : "unknown"));
        return labels;
    }

    private Map<String, Object> buildSpec() {
        var spec = new LinkedHashMap<String, Object>();
        if (apiVersion.requiresReplicas) {
            spec.put("replicas", 1);
        } else {
            spec.put("shutdownPolicy", "Delete");
        }

        spec.put("shutdownTime", Instant.now().plus(lifetimeSeconds, ChronoUnit.SECONDS).toString());

        spec.put("podTemplate", buildPodTemplate());
        return spec;
    }

    private Map<String, Object> buildPodTemplate() {
        var template = new LinkedHashMap<String, Object>();
        template.put("spec", buildPodSpec());
        return template;
    }

    private Map<String, Object> buildPodSpec() {
        var podSpec = new LinkedHashMap<String, Object>();
        podSpec.put("containers", List.of(buildContainer()));
        podSpec.put("volumes", buildVolumes());
        // only the direct-CR path can carry these: a warm-pool claim takes its pod spec from the template
        if (placement.priorityClassName != null && !placement.priorityClassName.isBlank()) {
            podSpec.put("priorityClassName", placement.priorityClassName);
        }
        if (placement.nodeSelector != null) {
            podSpec.put("nodeSelector", placement.nodeSelector);
        }
        return podSpec;
    }

    private Map<String, Object> buildContainer() {
        var container = new LinkedHashMap<String, Object>();
        container.put("name", "sandbox");
        container.put("image", config.image != null ? config.image : SandboxConstants.DEFAULT_IMAGE);
        container.put("imagePullPolicy", "Always");
        container.put("ports", List.of(Map.of("containerPort", RUNTIME_PORT)));

        // Resources
        var memoryLimit = (config.memoryLimitMb != null ? config.memoryLimitMb : SandboxConstants.DEFAULT_MEMORY_LIMIT_MB) + "Mi";
        var cpuLimit = (config.cpuLimitMillicores != null ? config.cpuLimitMillicores : 500) + "m";
        container.put("resources", Map.of(
                "limits", Map.of("memory", memoryLimit, "cpu", cpuLimit),
                "requests", Map.of("memory", memoryLimit, "cpu", "100m")
        ));

        // Env
        var maxAsync = config.maxAsyncTasks != null ? config.maxAsyncTasks : 5;
        var env = new ArrayList<Map<String, String>>();
        env.add(Map.of("name", "HOME", "value", "/tmp"));
        env.add(Map.of("name", "MAX_ASYNC_TASKS", "value", String.valueOf(maxAsync)));
        for (var entry : SandboxConstants.SANDBOX_GIT_ENV.entrySet()) {
            env.add(Map.of("name", entry.getKey(), "value", entry.getValue()));
        }
        if (config.env != null) {
            for (var entry : config.env.entrySet()) {
                env.add(Map.of("name", entry.getKey(), "value", entry.getValue()));
            }
        }
        container.put("env", env);

        container.put("volumeMounts", List.of(
                Map.of("name", "tmp", "mountPath", "/tmp"),
                Map.of("name", "skill", "mountPath", "/skill")
        ));
        return container;
    }

    private List<Map<String, Object>> buildVolumes() {
        var tmpVolume = new LinkedHashMap<String, Object>();
        tmpVolume.put("name", "tmp");
        tmpVolume.put("emptyDir", Map.of("medium", "Memory", "sizeLimit",
                config.tmpSizeLimit != null ? config.tmpSizeLimit : "100Mi"));

        var skillVolume = new LinkedHashMap<String, Object>();
        skillVolume.put("name", "skill");
        skillVolume.put("emptyDir", Map.of("sizeLimit", "50Mi"));

        return List.of(tmpVolume, skillVolume);
    }

    private String sanitizeLabel(String value) {
        var sanitized = value.replaceAll("[^A-Za-z0-9_.\\-]", "_");
        if (sanitized.length() > 63) sanitized = sanitized.substring(0, 63);
        sanitized = sanitized.replaceAll("^[^A-Za-z0-9]+", "");
        sanitized = sanitized.replaceAll("[^A-Za-z0-9]+$", "");
        return sanitized.isEmpty() ? "unknown" : sanitized;
    }
}
