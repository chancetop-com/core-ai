package ai.core.server.sandbox.admin;

import ai.core.api.server.sandbox.AdminSandboxItemView;
import ai.core.server.sandbox.SandboxBindingEntry;
import ai.core.server.sandbox.SandboxManager;
import ai.core.server.sandbox.agentsandbox.AgentSandboxClient;
import ai.core.server.sandbox.agentsandbox.AgentSandboxExtensionsClient;
import ai.core.server.sandbox.kubernetes.KubernetesClient;
import ai.core.server.sandbox.kubernetes.KubernetesPodDiagnostics;

import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * @author xander
 */
final class AdminSandboxItemBuilder {
    static AdminSandboxItemView buildClaimItem(AgentSandboxExtensionsClient.SandboxClaim claim,
                                               AgentSandboxClient.SandboxCR backingCr,
                                               KubernetesClient.PodInfo pod,
                                               SandboxBindingEntry binding,
                                               SandboxManager.SandboxEntry local) {
        var item = baseItem(claim.getName(), "claim", binding, local);
        item.createdAt = claim.metadata != null ? claim.metadata.creationTimestamp : null;
        item.shutdownTime = claim.spec != null && claim.spec.lifecycle != null ? claim.spec.lifecycle.shutdownTime : null;
        fillLabels(item, claim.metadata != null ? claim.metadata.labels : null);
        finalizeReconciliationState(item, binding, local);
        if (claim.status != null && claim.status.sandbox != null && claim.status.sandbox.podIPs != null
                && claim.status.sandbox.podIPs.length > 0) {
            item.podIp = claim.status.sandbox.podIPs[0];
        }
        if (backingCr != null && item.podIp == null && backingCr.status != null
                && backingCr.status.podIPs != null && backingCr.status.podIPs.length > 0) {
            item.podIp = backingCr.status.podIPs[0];
        }
        applyPodInfo(item, pod);
        item.status = deriveClaimStatus(claim, pod, item.failureCode);
        return item;
    }

    static AdminSandboxItemView buildDirectCrItem(AgentSandboxClient.SandboxCR cr,
                                                  KubernetesClient.PodInfo pod,
                                                  SandboxBindingEntry binding,
                                                  SandboxManager.SandboxEntry local) {
        var item = baseItem(cr.getName(), "direct", binding, local);
        item.createdAt = cr.metadata != null ? cr.metadata.creationTimestamp : null;
        item.shutdownTime = cr.spec != null ? cr.spec.shutdownTime : null;
        fillLabels(item, cr.metadata != null ? cr.metadata.labels : null);
        finalizeReconciliationState(item, binding, local);
        if (cr.status != null && cr.status.podIPs != null && cr.status.podIPs.length > 0) {
            item.podIp = cr.status.podIPs[0];
        }
        applyPodInfo(item, pod);
        item.status = deriveDirectStatus(cr, pod, item.failureCode);
        return item;
    }

    static AdminSandboxItemView baseItem(String sandboxId, String kind, SandboxBindingEntry binding,
                                         SandboxManager.SandboxEntry local) {
        var item = new AdminSandboxItemView();
        item.sandboxId = sandboxId;
        item.kind = kind;
        item.trackedLocally = local != null;
        item.restartCount = 0;
        if (binding != null) {
            item.sessionId = binding.sessionId();
            item.bindingUpdatedAt = AdminSandboxViews.formatIso(binding.updatedAt());
        }
        if (local != null) {
            if (item.sessionId == null) item.sessionId = local.sessionId;
            item.userId = local.userId;
            if (item.podIp == null) item.podIp = local.sandbox.ip();
        }
        finalizeReconciliationState(item, binding, local);
        return item;
    }

    static void finalizeReconciliationState(AdminSandboxItemView item, SandboxBindingEntry binding,
                                            SandboxManager.SandboxEntry local) {
        if (binding == null && "system".equals(item.userId)) {
            item.reconciliationState = "SYSTEM";
            return;
        }
        item.reconciliationState = binding != null || local != null ? "BOUND" : "ORPHAN_CR";
    }

    static void fillLabels(AdminSandboxItemView item, Map<String, String> labels) {
        if (labels == null) return;
        if (item.sessionId == null) item.sessionId = labels.get("core-ai/session-id");
        if (item.userId == null) item.userId = labels.get("core-ai/user-id");
    }

    static void applyPodInfo(AdminSandboxItemView item, KubernetesClient.PodInfo pod) {
        if (pod == null) return;
        item.podName = pod.getName();
        item.podPhase = pod.getPhase();
        if (pod.getIp() != null) item.podIp = pod.getIp();
        if (pod.spec != null) item.nodeName = pod.spec.nodeName;
        var diag = KubernetesPodDiagnostics.analyze(pod, List.of());
        item.restartCount = diag.restartCount();
        item.exitCode = diag.exitCode();
        item.k8sReason = diag.k8sReason();
        item.memoryLimitBytes = diag.memoryLimitBytes();
        if (diag.failureCode() != null) {
            item.failureCode = diag.failureCode();
            item.failureSummary = diag.summary();
        }
    }

    static KubernetesClient.PodInfo matchPodForCr(AgentSandboxClient.SandboxCR cr, String crName,
                                                  Map<String, KubernetesClient.PodInfo> podsByName) {
        if (crName != null) {
            var direct = podsByName.get(crName);
            if (direct != null) return direct;
        }
        if (cr == null || cr.status == null) return null;
        var ip = cr.status.podIPs != null && cr.status.podIPs.length > 0 ? cr.status.podIPs[0] : null;
        if (ip != null) {
            for (var pod : podsByName.values()) {
                if (ip.equals(pod.getIp())) return pod;
            }
        }
        if (crName != null) {
            for (var pod : podsByName.values()) {
                if (pod.getName() != null && pod.getName().startsWith(crName)) return pod;
            }
        }
        return null;
    }

    static String derivePodStatus(KubernetesClient.PodInfo pod, String failureCode) {
        if (failureCode != null && AdminSandboxViews.isHardFailure(failureCode)) return "ERROR";
        var phase = pod.getPhase() != null ? pod.getPhase().toUpperCase(Locale.ROOT) : "UNKNOWN";
        if ("RUNNING".equals(phase)) return "READY";
        if ("PENDING".equals(phase)) return "CREATING";
        return phase;
    }

    private static String deriveClaimStatus(AgentSandboxExtensionsClient.SandboxClaim claim,
                                            KubernetesClient.PodInfo pod, String failureCode) {
        if (failureCode != null && AdminSandboxViews.isHardFailure(failureCode)) return "ERROR";
        if (claim.status != null && claim.status.conditions != null) {
            for (var c : claim.status.conditions) {
                if ("Failed".equals(c.type) && "True".equals(c.status)) return "ERROR";
                if ("Ready".equals(c.type) && "True".equals(c.status)) return "READY";
            }
        }
        return pod != null && "Running".equalsIgnoreCase(pod.getPhase()) ? "READY" : "CREATING";
    }

    private static String deriveDirectStatus(AgentSandboxClient.SandboxCR cr,
                                             KubernetesClient.PodInfo pod, String failureCode) {
        if (failureCode != null && AdminSandboxViews.isHardFailure(failureCode)) return "ERROR";
        if (cr.status != null && cr.status.conditions != null) {
            for (var c : cr.status.conditions) {
                if ("Failed".equals(c.type) && "True".equals(c.status)) return "ERROR";
                if ("Ready".equals(c.type) && "True".equals(c.status)) return "READY";
            }
        }
        return pod != null && "Running".equalsIgnoreCase(pod.getPhase()) ? "READY" : "CREATING";
    }

    private AdminSandboxItemBuilder() {
    }
}
