package ai.core.server.sandbox.kubernetes;

import ai.core.server.sandbox.admin.SandboxFailureCode;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * @author xander
 */
class KubernetesPodDiagnosticsTest {
    @Test
    void detectsContainerOomKilledFromLastStateAfterRestart() {
        var pod = pod("sb-oom-1", "Running", null, null, "2Gi");
        var cs = new KubernetesPodDetails.ContainerStatus();
        cs.name = "sandbox";
        cs.ready = Boolean.TRUE;
        cs.restartCount = 2;
        cs.lastState = new KubernetesPodDetails.ContainerState();
        cs.lastState.terminated = new KubernetesPodDetails.TerminatedState();
        cs.lastState.terminated.reason = "OOMKilled";
        cs.lastState.terminated.exitCode = 137;
        cs.lastState.terminated.finishedAt = "2026-12-07T02:10:00Z";
        pod.status.containerStatuses = List.of(cs);

        var diag = KubernetesPodDiagnostics.analyze(pod, List.of());

        assertEquals(SandboxFailureCode.CONTAINER_OOM_KILLED, diag.failureCode());
        assertEquals("OOMKilled", diag.k8sReason());
        assertEquals(137, diag.exitCode());
        assertEquals(2, diag.restartCount());
        assertEquals(2L * 1024 * 1024 * 1024, diag.memoryLimitBytes());
        assertTrue(diag.summary().contains("OOMKilled"));
        assertTrue(diag.summary().contains("2Gi"));
    }

    @Test
    void detectsPodEvictedAndImagePullErrorAndUnschedulable() {
        var evictedPod = pod("sb-evict", "Failed", "Evicted", "The node was low on resource: ephemeral-storage.", "1Gi");
        var evictedDiag = KubernetesPodDiagnostics.analyze(evictedPod, List.of());
        assertEquals(SandboxFailureCode.POD_EVICTED, evictedDiag.failureCode());
        assertEquals("Evicted", evictedDiag.k8sReason());

        var imgPod = pod("sb-img", "Pending", null, null, "1Gi");
        var cs = new KubernetesPodDetails.ContainerStatus();
        cs.name = "sandbox";
        cs.ready = Boolean.FALSE;
        cs.restartCount = 0;
        cs.state = new KubernetesPodDetails.ContainerState();
        cs.state.waiting = new KubernetesPodDetails.WaitingState();
        cs.state.waiting.reason = "ImagePullBackOff";
        cs.state.waiting.message = "Back-off pulling image";
        imgPod.status.containerStatuses = List.of(cs);
        var imgDiag = KubernetesPodDiagnostics.analyze(imgPod, List.of());
        assertEquals(SandboxFailureCode.IMAGE_PULL_ERROR, imgDiag.failureCode());
        assertEquals("ImagePullBackOff", imgDiag.k8sReason());

        var schedPod = pod("sb-sched", "Pending", null, null, null);
        var cond = new KubernetesClient.PodInfo.Condition();
        cond.type = "PodScheduled";
        cond.status = "False";
        cond.reason = "Unschedulable";
        cond.message = "0/3 nodes are available: insufficient memory";
        schedPod.status.conditions = new KubernetesClient.PodInfo.Condition[]{cond};
        var schedDiag = KubernetesPodDiagnostics.analyze(schedPod, List.of());
        assertEquals(SandboxFailureCode.POD_UNSCHEDULABLE, schedDiag.failureCode());
        assertTrue(schedDiag.summary().contains("insufficient memory"));
    }

    @Test
    void reportsPodGoneWhenPodIsMissingAndHealthyWhenNoFailures() {
        var missing = KubernetesPodDiagnostics.analyze(null, List.of());
        assertEquals(SandboxFailureCode.POD_GONE, missing.failureCode());

        var healthy = pod("sb-ok", "Running", null, null, "512Mi");
        var diag = KubernetesPodDiagnostics.analyze(healthy, List.of());
        assertNull(diag.failureCode());
        assertEquals(512L * 1024 * 1024, diag.memoryLimitBytes());
    }

    private KubernetesClient.PodInfo pod(String name, String phase, String reason, String message, String memoryLimit) {
        var pod = new KubernetesClient.PodInfo();
        pod.metadata = new KubernetesClient.PodInfo.PodMetadata();
        pod.metadata.name = name;
        pod.status = new KubernetesClient.PodInfo.PodStatus();
        pod.status.phase = phase;
        pod.status.reason = reason;
        pod.status.message = message;
        if (memoryLimit != null) {
            var container = new KubernetesPodDetails.ContainerSpec();
            container.name = "sandbox";
            container.resources = new KubernetesPodDetails.ResourceRequirements();
            container.resources.limits = Map.of("memory", memoryLimit);
            pod.spec = new KubernetesPodDetails.PodSpec();
            pod.spec.containers = List.of(container);
        }
        return pod;
    }
}
