package ai.core.server.sandbox.admin;

import ai.core.sandbox.Sandbox;
import ai.core.sandbox.SandboxProvider;
import ai.core.server.sandbox.SandboxQuotaExceededException;
import ai.core.server.sandbox.agentsandbox.AgentSandbox;
import ai.core.server.sandbox.agentsandbox.AgentSandboxClient;
import ai.core.server.sandbox.agentsandbox.AgentSandboxExtensionsClient;
import ai.core.server.sandbox.agentsandbox.AgentSandboxKind;
import ai.core.server.sandbox.agentsandbox.AgentSandboxProvider;
import ai.core.server.sandbox.kubernetes.KubernetesClient;
import ai.core.server.sandbox.kubernetes.KubernetesPodDetails;
import ai.core.server.sandbox.kubernetes.KubernetesPodDiagnostics;
import ai.core.server.sandbox.kubernetes.KubernetesSandboxProvider;
import ai.core.tool.ToolCallResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * @author xander
 */
public class SandboxDiagnosticAuditor {
    private static final Logger LOGGER = LoggerFactory.getLogger(SandboxDiagnosticAuditor.class);
    private static final long BOUNDED_INSPECT_TIMEOUT_MS = 1500L;

    private final SandboxEventRecorder recorder;
    private final SandboxProvider provider;

    public SandboxDiagnosticAuditor(SandboxEventRecorder recorder, SandboxProvider provider) {
        this.recorder = recorder;
        this.provider = provider;
    }

    public SandboxEventRecorder recorder() {
        return recorder;
    }

    public KubernetesPodDiagnostics.PodDiagnostic inspectSandboxPod(String sandboxId, String kind) {
        var pod = resolvePod(sandboxId, kind);
        var events = pod != null ? listEvents(pod.getName()) : listEvents(sandboxId);
        return KubernetesPodDiagnostics.analyze(pod, events);
    }

    public KubernetesClient.PodInfo resolvePod(String sandboxId, String kind) {
        if (sandboxId == null || sandboxId.isBlank()) return null;
        try {
            if (provider instanceof AgentSandboxProvider agentProvider) {
                return resolveAgentSandboxPod(agentProvider, sandboxId, kind);
            }
            if (provider instanceof KubernetesSandboxProvider k8sProvider) {
                return k8sProvider.kubernetesClient().getPod(sandboxId).orElse(null);
            }
        } catch (Exception e) {
            LOGGER.debug("failed to resolve pod for sandbox diagnostic: id={}, error={}", sandboxId, e.getMessage());
        }
        return null;
    }

    public List<KubernetesPodDetails.K8sEvent> listEvents(String objectName) {
        if (objectName == null || objectName.isBlank()) return List.of();
        try {
            var k8s = kubernetesClient();
            return k8s == null ? List.of() : k8s.listEventsForObject(objectName);
        } catch (Exception e) {
            LOGGER.debug("failed to list K8s events: object={}, error={}", objectName, e.getMessage());
            return List.of();
        }
    }

    public String getPodLogs(String sandboxId, String kind, int tailLines, boolean previous) {
        var k8s = kubernetesClient();
        if (k8s == null) return "Kubernetes client is not configured for this provider.";
        var pod = resolvePod(sandboxId, kind);
        if (pod == null || pod.getName() == null) {
            return "Sandbox pod not found in Kubernetes: " + sandboxId;
        }
        return k8s.getPodLogs(pod.getName(), Math.min(Math.max(tailLines, 10), 2000), previous);
    }

    public void onAcquireFailed(String sessionId, String userId, RuntimeException error) {
        var code = classifyAcquireError(error);
        var msg = error != null && error.getMessage() != null ? error.getMessage() : "Sandbox acquisition failed";
        recorder.recordSimple(new SandboxEventRecorder.EventContext("pending", sessionId, userId),
                "FAILED", "ERROR", code, msg);
    }

    public void onQuotaRejected(String sessionId, String userId, String reason) {
        recorder.recordSimple(new SandboxEventRecorder.EventContext("pending", sessionId, userId),
                "FAILED", "WARN", SandboxFailureCode.QUOTA_EXCEEDED, reason);
    }

    public void onAcquired(Sandbox sandbox, String sessionId, String userId, long durationMs) {
        if (sandbox == null) return;
        var row = baseRow(sandbox, sessionId, userId, "CREATED", "INFO");
        row.summary = "Sandbox ready in " + durationMs + "ms";
        recorder.record(row);
    }

    public void onAttached(Sandbox sandbox, String sessionId, String userId) {
        if (sandbox == null) return;
        var row = baseRow(sandbox, sessionId, userId, "REATTACHED", "INFO");
        row.summary = "Reattached to existing remote sandbox";
        recorder.record(row);
    }

    public void onBeforeReplace(Sandbox oldSandbox, String sessionId, String userId) {
        if (oldSandbox == null) return;
        var kind = sandboxKind(oldSandbox);
        var snapshot = inspectBounded(oldSandbox.getId(), kind);
        var row = baseRow(oldSandbox, sessionId, userId, "REPLACED", "ERROR");
        applyPodDiagnostic(row, snapshot.pod(), snapshot.diag(),
                "Sandbox replaced after becoming unhealthy or unreachable");
        recorder.record(row);
    }

    public void onClusterExpired(String sandboxId, String kind, String sessionId, String userId, String deadline) {
        if (sandboxId == null || sandboxId.isBlank()) return;
        var snapshot = inspectBounded(sandboxId, kind);
        var row = new PgSandboxEventRow();
        row.sandboxId = sandboxId;
        row.sessionId = sessionId;
        row.userId = userId;
        row.sandboxKind = kind;
        row.eventType = "EXPIRED";
        row.severity = snapshot.diag() != null && snapshot.diag().failureCode() != null ? "WARN" : "INFO";
        row.failureCode = snapshot.diag() != null && snapshot.diag().failureCode() != null
                ? snapshot.diag().failureCode() : SandboxFailureCode.TTL_EXPIRED;
        applyPodDiagnostic(row, snapshot.pod(), snapshot.diag(),
                "Cluster cleanup deleted expired sandbox (deadline=" + deadline + ")");
        recorder.record(row);
    }

    private PodSnapshot inspectBounded(String sandboxId, String kind) {
        if (kubernetesClient() == null) return new PodSnapshot(null, null);
        try {
            return CompletableFuture.supplyAsync(() -> {
                var pod = resolvePod(sandboxId, kind);
                var events = pod != null ? listEvents(pod.getName()) : listEvents(sandboxId);
                return new PodSnapshot(pod, KubernetesPodDiagnostics.analyze(pod, events));
            }).orTimeout(BOUNDED_INSPECT_TIMEOUT_MS, TimeUnit.MILLISECONDS).join();
        } catch (RuntimeException e) {
            LOGGER.debug("bounded K8s diagnostic capture timed out or failed: id={}, error={}", sandboxId, e.getMessage());
            return new PodSnapshot(null, null);
        }
    }

    public void onRestoreDegraded(Sandbox sandbox, String sessionId, String userId) {
        var id = sandbox != null ? sandbox.getId() : "pending";
        recorder.recordSimple(new SandboxEventRecorder.EventContext(id, sessionId, userId),
                "RESTORE_DEGRADED", "WARN", SandboxFailureCode.SNAPSHOT_RESTORE_DEGRADED,
                "Snapshot restore failed; started from a clean sandbox");
    }

    public void onToolResult(Sandbox sandbox, String sessionId, String userId, String toolName, ToolCallResult result) {
        if (sandbox == null || result == null) return;
        var stats = result.getStats();
        if (stats != null && Boolean.TRUE.equals(stats.get("oomKilled"))) {
            var row = baseRow(sandbox, sessionId, userId, "SUBPROCESS_OOM", "ERROR");
            row.failureCode = SandboxFailureCode.SUBPROCESS_OOM_KILLED;
            row.exitCode = 137;
            row.summary = "Subprocess OOMKilled during " + toolName;
            recorder.record(row);
            return;
        }
        if (stats != null && "SYNC_COMMAND_TIMEOUT".equals(stats.get("errorCode"))) {
            recorder.recordSimple(new SandboxEventRecorder.EventContext(sandbox.getId(), sessionId, userId),
                    "FAILED", "WARN", SandboxFailureCode.RUNTIME_TIMEOUT, "Sync tool timed out: " + toolName);
            return;
        }
        var text = result.getResult();
        if (text != null && result.isFailed() && text.toLowerCase(Locale.ROOT).contains("no space left on device")) {
            recorder.recordSimple(new SandboxEventRecorder.EventContext(sandbox.getId(), sessionId, userId),
                    "FAILED", "ERROR", SandboxFailureCode.DISK_FULL, "Disk full (ENOSPC) during " + toolName);
        }
    }

    public void onEvicted(Sandbox sandbox, String sessionId, String userId) {
        if (sandbox == null) return;
        var row = baseRow(sandbox, sessionId, userId, "EVICTED", "WARN");
        row.failureCode = SandboxFailureCode.IDLE_EVICTED;
        row.summary = "Sandbox evicted to free per-user quota";
        recorder.record(row);
    }

    public void onExpired(Sandbox sandbox, String sessionId, String userId) {
        if (sandbox == null) return;
        var kind = sandboxKind(sandbox);
        var snapshot = inspectBounded(sandbox.getId(), kind);
        var diag = snapshot.diag();
        var row = baseRow(sandbox, sessionId, userId, "EXPIRED", "INFO");
        row.failureCode = diag != null && diag.failureCode() != null ? diag.failureCode() : SandboxFailureCode.TTL_EXPIRED;
        if (diag != null && diag.failureCode() != null) {
            row.severity = "WARN";
        }
        applyPodDiagnostic(row, snapshot.pod(), diag, "Sandbox expired after TTL inactivity");
        recorder.record(row);
    }

    public void onSnapshotFailed(String sandboxId, String sessionId, String userId, String message) {
        var resolvedSandboxId = sandboxId != null && !sandboxId.isBlank() ? sandboxId : "unknown";
        var ctx = new SandboxEventRecorder.EventContext(resolvedSandboxId, sessionId, userId);
        recorder.recordSimple(ctx, "SNAPSHOT_FAILED", "ERROR", SandboxFailureCode.SNAPSHOT_CAPTURE_FAILED,
                "Snapshot capture failed: " + (message != null ? message : "unknown error"));
    }

    private void applyPodDiagnostic(PgSandboxEventRow row, KubernetesClient.PodInfo pod,
                                    KubernetesPodDiagnostics.PodDiagnostic diag, String fallbackSummary) {
        if (pod != null) {
            row.podName = pod.getName();
            row.podPhase = pod.getPhase();
        }
        if (diag == null) {
            row.summary = fallbackSummary;
            return;
        }
        if (diag.failureCode() != null) row.failureCode = diag.failureCode();
        row.k8sReason = diag.k8sReason();
        row.exitCode = diag.exitCode();
        row.restartCount = diag.restartCount();
        row.detailJson = diag.detailJson();
        row.summary = diag.summary() != null && !diag.summary().isBlank() ? diag.summary() : fallbackSummary;
    }

    private PgSandboxEventRow baseRow(Sandbox sandbox, String sessionId, String userId, String eventType, String severity) {
        var row = new PgSandboxEventRow();
        row.sandboxId = sandbox.getId();
        row.sessionId = sessionId;
        row.userId = userId;
        row.sandboxKind = sandboxKind(sandbox);
        row.eventType = eventType;
        row.severity = severity;
        return row;
    }

    private String sandboxKind(Sandbox sandbox) {
        if (sandbox instanceof AgentSandbox agentSandbox) {
            return agentSandbox.kind() == AgentSandboxKind.CLAIM ? "claim" : "direct";
        }
        return provider instanceof KubernetesSandboxProvider ? "pod" : "other";
    }

    private String classifyAcquireError(RuntimeException error) {
        if (error instanceof SandboxQuotaExceededException) return SandboxFailureCode.QUOTA_EXCEEDED;
        var msg = error != null && error.getMessage() != null ? error.getMessage().toLowerCase(Locale.ROOT) : "";
        if (msg.contains("sandboxclaim") && msg.contains("timeout")) return SandboxFailureCode.WARM_POOL_EXHAUSTED;
        if (msg.contains("timeout")) return SandboxFailureCode.CREATE_TIMEOUT;
        if (msg.contains("imagepull")) return SandboxFailureCode.IMAGE_PULL_ERROR;
        return SandboxFailureCode.PROVIDER_ERROR;
    }

    private KubernetesClient kubernetesClient() {
        if (provider instanceof AgentSandboxProvider agentProvider) return agentProvider.kubernetesClient();
        if (provider instanceof KubernetesSandboxProvider k8sProvider) return k8sProvider.kubernetesClient();
        return null;
    }

    private KubernetesClient.PodInfo resolveAgentSandboxPod(AgentSandboxProvider agentProvider, String sandboxId, String kind) {
        var k8s = agentProvider.kubernetesClient();
        if (k8s == null) return null;
        var crName = resolveCrName(agentProvider, sandboxId, kind);
        Optional<AgentSandboxClient.SandboxCR> crOpt = agentProvider.client() != null
                ? agentProvider.client().getSandbox(crName)
                : Optional.empty();
        if (crOpt.isPresent() && crOpt.get().status != null && crOpt.get().status.selector != null
                && !crOpt.get().status.selector.isBlank()) {
            var pods = k8s.listPods(crOpt.get().status.selector);
            if (!pods.isEmpty()) return pods.getFirst();
        }
        return k8s.getPod(crName).orElse(null);
    }

    private String resolveCrName(AgentSandboxProvider agentProvider, String sandboxId, String kind) {
        if (kind != null && !"claim".equalsIgnoreCase(kind)) return sandboxId;
        var ext = agentProvider.extensionsClient();
        if (ext == null) return sandboxId;
        Optional<AgentSandboxExtensionsClient.SandboxClaim> claimOpt = ext.getClaim(sandboxId);
        if (claimOpt.isEmpty()) return sandboxId;
        var claim = claimOpt.get();
        if (claim.status == null || claim.status.sandbox == null || claim.status.sandbox.name == null) {
            return sandboxId;
        }
        return claim.status.sandbox.name;
    }

    private record PodSnapshot(KubernetesClient.PodInfo pod, KubernetesPodDiagnostics.PodDiagnostic diag) {
    }
}
