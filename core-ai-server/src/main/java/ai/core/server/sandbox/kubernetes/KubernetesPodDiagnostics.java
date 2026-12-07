package ai.core.server.sandbox.kubernetes;

import ai.core.server.sandbox.admin.SandboxFailureCode;
import ai.core.utils.JsonUtil;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;

/**
 * @author xander
 */
public final class KubernetesPodDiagnostics {
    public static PodDiagnostic analyze(KubernetesClient.PodInfo pod, List<KubernetesPodDetails.K8sEvent> events) {
        var safeEvents = events == null ? List.<KubernetesPodDetails.K8sEvent>of() : events;
        if (pod == null) {
            return new PodDiagnostic(SandboxFailureCode.POD_GONE, "NotFound", null, 0, null,
                    "Sandbox pod no longer exists in Kubernetes", buildDetailJson(null, safeEvents, null),
                    List.of(), safeEvents);
        }
        var memoryLimit = extractMemoryLimitBytes(pod);
        var containers = extractContainers(pod);
        int restarts = totalRestarts(containers);
        var finding = findPrimaryFinding(pod, containers, safeEvents, memoryLimit, restarts);
        var detailJson = buildDetailJson(pod, safeEvents, memoryLimit);
        return new PodDiagnostic(finding.failureCode(), finding.k8sReason(), finding.exitCode(), restarts,
                memoryLimit, finding.summary(), detailJson, containers, safeEvents);
    }

    public static Long parseMemoryQuantity(String raw) {
        if (raw == null || raw.isBlank()) return null;
        var s = raw.trim();
        try {
            if (s.endsWith("Ki")) return Long.parseLong(s.substring(0, s.length() - 2)) * 1024L;
            if (s.endsWith("Mi")) return Long.parseLong(s.substring(0, s.length() - 2)) * 1024L * 1024L;
            if (s.endsWith("Gi")) return Long.parseLong(s.substring(0, s.length() - 2)) * 1024L * 1024L * 1024L;
            if (s.endsWith("Ti")) return Long.parseLong(s.substring(0, s.length() - 2)) * 1024L * 1024L * 1024L * 1024L;
            if (s.endsWith("K") || s.endsWith("k")) return Long.parseLong(s.substring(0, s.length() - 1)) * 1_000L;
            if (s.endsWith("M")) return Long.parseLong(s.substring(0, s.length() - 1)) * 1_000_000L;
            if (s.endsWith("G")) return Long.parseLong(s.substring(0, s.length() - 1)) * 1_000_000_000L;
            return Long.valueOf(s);
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    private static Finding findPrimaryFinding(KubernetesClient.PodInfo pod, List<ContainerDiagnostic> containers,
                                              List<KubernetesPodDetails.K8sEvent> events, Long memoryLimit, int restarts) {
        var oomFinding = detectOom(containers, events, memoryLimit, restarts);
        if (oomFinding != null) return oomFinding;

        var podReason = pod.status != null ? pod.status.reason : null;
        var podMessage = pod.status != null ? pod.status.message : null;
        if ("Evicted".equalsIgnoreCase(podReason) || hasEventReason(events, "Evicted")) {
            var msg = podMessage != null && !podMessage.isBlank() ? podMessage : firstEventMessage(events, "Evicted");
            return new Finding(SandboxFailureCode.POD_EVICTED, "Evicted", null,
                    "Pod evicted by node" + (msg != null ? ": " + msg : ""));
        }

        var containerFinding = detectContainerWaitingOrError(containers, restarts);
        if (containerFinding != null) return containerFinding;

        var scheduleFinding = detectUnschedulable(pod, events);
        if (scheduleFinding != null) return scheduleFinding;

        if (pod.status != null && "Failed".equalsIgnoreCase(pod.status.phase)) {
            return new Finding(SandboxFailureCode.CRASH_LOOP, podReason != null ? podReason : "Failed", null,
                    "Pod failed" + (podMessage != null ? ": " + podMessage : ""));
        }
        return new Finding(null, podReason, null, null);
    }

    private static Finding detectOom(List<ContainerDiagnostic> containers, List<KubernetesPodDetails.K8sEvent> events,
                                     Long memoryLimit, int restarts) {
        for (var c : containers) {
            boolean reasonOom = "OOMKilled".equalsIgnoreCase(c.terminatedReason())
                    || "OOMKilled".equalsIgnoreCase(c.lastTerminatedReason());
            boolean exit137 = Integer.valueOf(137).equals(c.exitCode());
            if (reasonOom || exit137 && hasEventReason(events, "OOMKilling")) {
                var limitText = memoryLimit != null ? ", limit " + formatMiB(memoryLimit) : "";
                var summary = "Container " + c.name() + " OOMKilled (exit code "
                        + (c.exitCode() != null ? c.exitCode() : 137) + limitText + ", restarts=" + restarts + ")";
                return new Finding(SandboxFailureCode.CONTAINER_OOM_KILLED, "OOMKilled",
                        c.exitCode() != null ? c.exitCode() : 137, summary);
            }
        }
        if (hasEventReason(events, "OOMKilling")) {
            var msg = firstEventMessage(events, "OOMKilling");
            return new Finding(SandboxFailureCode.CONTAINER_OOM_KILLED, "OOMKilling", 137,
                    "Kubernetes reported OOMKilling" + (msg != null ? ": " + msg : ""));
        }
        return null;
    }

    private static Finding detectContainerWaitingOrError(List<ContainerDiagnostic> containers, int restarts) {
        for (var c : containers) {
            if ("ImagePullBackOff".equals(c.waitingReason()) || "ErrImagePull".equals(c.waitingReason())) {
                return new Finding(SandboxFailureCode.IMAGE_PULL_ERROR, c.waitingReason(), null,
                        "Image pull failed (" + c.waitingReason() + ")"
                                + (c.waitingMessage() != null ? ": " + c.waitingMessage() : ""));
            }
            if ("CrashLoopBackOff".equals(c.waitingReason())) {
                return new Finding(SandboxFailureCode.CRASH_LOOP, "CrashLoopBackOff", c.exitCode(),
                        "Container " + c.name() + " in CrashLoopBackOff (restarts=" + restarts + ")");
            }
            if (c.exitCode() != null && c.exitCode() != 0) {
                var reason = c.terminatedReason() != null ? c.terminatedReason() : c.lastTerminatedReason();
                return new Finding(SandboxFailureCode.CRASH_LOOP, reason != null ? reason : "Error", c.exitCode(),
                        "Container " + c.name() + " terminated with exit code " + c.exitCode()
                                + (reason != null ? " (" + reason + ")" : ""));
            }
        }
        return null;
    }

    private static Finding detectUnschedulable(KubernetesClient.PodInfo pod, List<KubernetesPodDetails.K8sEvent> events) {
        if (pod.status != null && pod.status.conditions != null) {
            for (var cond : pod.status.conditions) {
                if ("PodScheduled".equals(cond.type) && "False".equals(cond.status)) {
                    return new Finding(SandboxFailureCode.POD_UNSCHEDULABLE,
                            cond.reason != null ? cond.reason : "Unschedulable", null,
                            "Pod unschedulable" + (cond.message != null ? ": " + cond.message : ""));
                }
            }
        }
        if (hasEventReason(events, "FailedScheduling")) {
            var msg = firstEventMessage(events, "FailedScheduling");
            return new Finding(SandboxFailureCode.POD_UNSCHEDULABLE, "FailedScheduling", null,
                    "Pod scheduling failed" + (msg != null ? ": " + msg : ""));
        }
        return null;
    }

    private static List<ContainerDiagnostic> extractContainers(KubernetesClient.PodInfo pod) {
        var result = new ArrayList<ContainerDiagnostic>();
        if (pod.status == null) return result;
        appendContainers(result, pod.status.initContainerStatuses);
        appendContainers(result, pod.status.containerStatuses);
        return result;
    }

    private static void appendContainers(List<ContainerDiagnostic> out, List<KubernetesPodDetails.ContainerStatus> statuses) {
        if (statuses == null) return;
        for (var st : statuses) {
            var waitReason = st.state != null && st.state.waiting != null ? st.state.waiting.reason : null;
            var waitMsg = st.state != null && st.state.waiting != null ? st.state.waiting.message : null;
            var term = st.state != null ? st.state.terminated : null;
            var lastTerm = st.lastState != null ? st.lastState.terminated : null;
            var exitCode = term != null && term.exitCode != null ? term.exitCode
                    : lastTerm != null ? lastTerm.exitCode : null;
            var finishedAt = term != null && term.finishedAt != null ? term.finishedAt
                    : lastTerm != null ? lastTerm.finishedAt : null;
            var termReason = term != null ? term.reason : null;
            var lastTermReason = lastTerm != null ? lastTerm.reason : null;
            var termMsg = term != null && term.message != null ? term.message
                    : lastTerm != null ? lastTerm.message : null;
            out.add(new ContainerDiagnostic(st.name, Boolean.TRUE.equals(st.ready),
                    st.restartCount != null ? st.restartCount : 0, st.image, waitReason, waitMsg,
                    termReason, lastTermReason, exitCode, finishedAt, termMsg));
        }
    }

    private static int totalRestarts(List<ContainerDiagnostic> containers) {
        int sum = 0;
        for (var c : containers) {
            sum += c.restartCount();
        }
        return sum;
    }

    private static Long extractMemoryLimitBytes(KubernetesClient.PodInfo pod) {
        if (pod.spec == null || pod.spec.containers == null) return null;
        for (var c : pod.spec.containers) {
            if (c.resources == null || c.resources.limits == null) continue;
            var parsed = parseMemoryQuantity(c.resources.limits.get("memory"));
            if (parsed != null) return parsed;
        }
        return null;
    }

    private static boolean hasEventReason(List<KubernetesPodDetails.K8sEvent> events, String reason) {
        for (var e : events) {
            if (reason.equalsIgnoreCase(e.reason)) return true;
        }
        return false;
    }

    private static String firstEventMessage(List<KubernetesPodDetails.K8sEvent> events, String reason) {
        for (var e : events) {
            if (reason.equalsIgnoreCase(e.reason) && e.message != null && !e.message.isBlank()) {
                return e.message;
            }
        }
        return null;
    }

    private static String formatMiB(long bytes) {
        long mib = bytes / (1024L * 1024L);
        if (mib >= 1024 && mib % 1024 == 0) {
            return (mib / 1024) + "Gi";
        }
        return mib + "Mi";
    }

    private static String buildDetailJson(KubernetesClient.PodInfo pod, List<KubernetesPodDetails.K8sEvent> events,
                                          Long memoryLimit) {
        var map = new LinkedHashMap<String, Object>();
        if (pod != null) {
            map.put("podName", pod.getName());
            map.put("phase", pod.getPhase());
            if (pod.spec != null && pod.spec.nodeName != null) map.put("nodeName", pod.spec.nodeName);
            if (pod.status != null && pod.status.reason != null) map.put("podReason", pod.status.reason);
            if (pod.status != null && pod.status.message != null) map.put("podMessage", pod.status.message);
        }
        if (memoryLimit != null) map.put("memoryLimitBytes", memoryLimit);
        var warningEvents = new ArrayList<String>();
        for (var e : events) {
            if ("Warning".equalsIgnoreCase(e.type) || isDiagnosticReason(e.reason)) {
                warningEvents.add((e.reason != null ? e.reason : "Event") + ": " + (e.message != null ? e.message : ""));
            }
            if (warningEvents.size() >= 10) break;
        }
        if (!warningEvents.isEmpty()) map.put("k8sEvents", warningEvents);
        return JsonUtil.toJson(map);
    }

    private static boolean isDiagnosticReason(String reason) {
        if (reason == null) return false;
        var lower = reason.toLowerCase(Locale.ROOT);
        return lower.contains("oom") || lower.contains("evict") || lower.contains("fail") || lower.contains("kill");
    }

    private KubernetesPodDiagnostics() {
    }

    private record Finding(String failureCode, String k8sReason, Integer exitCode, String summary) {
    }

    public record ContainerDiagnostic(
            String name,
            boolean ready,
            int restartCount,
            String image,
            String waitingReason,
            String waitingMessage,
            String terminatedReason,
            String lastTerminatedReason,
            Integer exitCode,
            String finishedAt,
            String terminatedMessage
    ) {
    }

    public record PodDiagnostic(
            String failureCode,
            String k8sReason,
            Integer exitCode,
            int restartCount,
            Long memoryLimitBytes,
            String summary,
            String detailJson,
            List<ContainerDiagnostic> containers,
            List<KubernetesPodDetails.K8sEvent> events
    ) {
    }
}
