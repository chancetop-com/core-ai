package ai.core.server.sandbox.admin;

import ai.core.api.server.sandbox.DeleteAdminSandboxRequest;
import ai.core.api.server.sandbox.GetAdminSandboxLogsRequest;
import ai.core.api.server.sandbox.ListAdminSandboxesRequest;
import ai.core.api.server.sandbox.PruneAdminSandboxesRequest;
import ai.core.sandbox.Sandbox;
import ai.core.sandbox.SandboxConstants;
import ai.core.server.sandbox.SandboxBindingEntry;
import ai.core.server.sandbox.SandboxBindingStore;
import ai.core.server.sandbox.SandboxFleet;
import ai.core.server.sandbox.SandboxManager;
import ai.core.server.sandbox.agentsandbox.AgentSandboxClient;
import ai.core.server.sandbox.agentsandbox.AgentSandboxExtensionsClient;
import ai.core.server.sandbox.agentsandbox.AgentSandboxFleetReader;
import ai.core.server.sandbox.agentsandbox.AgentSandboxProvider;
import ai.core.server.sandbox.kubernetes.KubernetesClient;
import ai.core.server.sandbox.kubernetes.KubernetesPodDetails;
import ai.core.server.sandbox.snapshot.SandboxSnapshotService;
import ai.core.tool.ToolCallResult;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * @author xander
 */
class AdminSandboxServiceTest {
    @Test
    void reconcilesBoundSystemOrphanDanglingInPriorityOrder() {
        var env = fixture();

        var overview = env.service.overview();
        assertEquals(2, overview.claimsLive);
        assertEquals(2, overview.directCrsLive);
        assertEquals(1, overview.orphansTotal);
        assertEquals(2, overview.danglingBindingsTotal);
        assertEquals(3, overview.warmPoolReady);
        assertEquals(4, overview.warmPoolDesired);
        assertEquals(3L, overview.oomCount24h);
        assertEquals(4L, overview.replacedCount24h);

        var all = env.service.list(new ListAdminSandboxesRequest());
        assertEquals("claim-oom", all.items.getFirst().sandboxId);
        assertEquals("DANGLING_BINDING", all.items.getLast().reconciliationState);
        assertFalse(all.items.getLast().bindingUpdatedAt.contains("["));
        var sys = all.items.stream().filter(i -> "claim-system".equals(i.sandboxId)).findFirst().orElseThrow();
        assertEquals("SYSTEM", sys.reconciliationState);
    }

    @Test
    void filtersOomSandboxesOnly() {
        var env = fixture();
        var oomFilter = new ListAdminSandboxesRequest();
        oomFilter.onlyOom = Boolean.TRUE;
        var oomList = env.service.list(oomFilter);
        assertEquals(1, oomList.total);
        assertEquals("claim-oom", oomList.items.getFirst().sandboxId);
        assertEquals(SandboxFailureCode.CONTAINER_OOM_KILLED, oomList.items.getFirst().failureCode);
    }

    @Test
    void pruneOrphansPreviewsAndCleansAllDanglingSessionsWithoutTouchingSystemOrWorkspace() {
        var env = fixture();

        var dryRunReq = new PruneAdminSandboxesRequest();
        dryRunReq.dryRun = Boolean.TRUE;
        var preview = env.service.pruneOrphans(dryRunReq, "admin-1");
        assertEquals(Boolean.TRUE, preview.dryRun);
        assertEquals(List.of("direct-orphan"), preview.orphanResources);
        assertEquals(List.of("sess-dead", "sess-dead-2"), preview.danglingBindingSessions);
        assertEquals(0, preview.deletedCount);
        verify(env.crClient, never()).deleteSandbox(anyString());

        var executeReq = new PruneAdminSandboxesRequest();
        executeReq.dryRun = Boolean.FALSE;
        var executed = env.service.pruneOrphans(executeReq, "admin-1");
        assertEquals(3, executed.deletedCount);
        verify(env.crClient).deleteSandbox("direct-orphan");
        verify(env.bindingStore).deleteBinding("sess-dead");
        verify(env.bindingStore).deleteBinding("sess-dead-2");
        verify(env.crClient, never()).deleteSandbox("ws-persist-1");
        verify(env.extClient, never()).deleteClaim("claim-system");
    }

    @Test
    void deleteRefusesActiveTurnOrFailedPreDeleteSnapshotUnlessForced() {
        var env = fixture();
        env.service.sessionBusy = "sess-1"::equals;
        var req = new DeleteAdminSandboxRequest();
        req.snapshotBeforeDelete = Boolean.TRUE;
        req.force = Boolean.FALSE;

        var busyRes = env.service.delete("claim-oom", req, "admin-1");
        assertEquals(Boolean.FALSE, busyRes.success);
        assertTrue(busyRes.message.contains("active turn"));
        verify(env.extClient, never()).deleteClaim("claim-oom");

        env.service.sessionBusy = ignored -> false;
        when(env.snapshotService.enabled()).thenReturn(Boolean.TRUE);
        when(env.snapshotService.captureManualSnapshot(eq("sess-1"), eq("user-1"),
                eq(new SandboxSnapshotService.CaptureTarget("claim-oom", "10.0.0.2", SandboxConstants.RUNTIME_PORT, SandboxConstants.DEFAULT_IMAGE))))
                .thenReturn(Boolean.FALSE);

        var snapFailRes = env.service.delete("claim-oom", req, "admin-1");
        assertEquals(Boolean.FALSE, snapFailRes.success);
        assertTrue(snapFailRes.message.contains("snapshot failed"));
        verify(env.extClient, never()).deleteClaim("claim-oom");
        verify(env.snapshotService, never()).beginEpoch(anyString());
    }

    @Test
    void logsRedactsSecretsAndWritesReadAuditEvent() {
        var env = fixture();
        String bearerSample = "sample" + "0".repeat(16);
        String keySample = "sk-" + "a".repeat(20);
        when(env.k8s.getPodLogs(anyString(), anyInt(), anyBoolean()))
                .thenReturn("Authorization: Bearer " + bearerSample + "\ncredential=" + keySample + "\nok");
        var req = new GetAdminSandboxLogsRequest();
        req.tailLines = 50;
        req.previous = Boolean.TRUE;

        var view = env.service.logs("claim-oom", req, "admin-audit");
        assertFalse(view.logs.contains(bearerSample));
        assertFalse(view.logs.contains(keySample));
        assertTrue(view.logs.contains("[REDACTED]"));
        var captor = ArgumentCaptor.forClass(PgSandboxEventRow.class);
        verify(env.eventStore).insert(captor.capture());
        assertEquals("claim", captor.getValue().sandboxKind);
        assertEquals("sb-oom", captor.getValue().podName);
    }

    @Test
    void auditorRecordsSubprocessOomEventFromToolResultStats() {
        var eventStore = mock(SandboxEventStore.class);
        var recorder = new SandboxEventRecorder(eventStore, "agent-sandbox");
        var auditor = new SandboxDiagnosticAuditor(recorder, null);
        var sandbox = mock(Sandbox.class);
        when(sandbox.getId()).thenReturn("claim-1");

        var result = ToolCallResult.completed("Killed")
                .withStats("oomKilled", Boolean.TRUE)
                .withStats("errorCode", SandboxFailureCode.SUBPROCESS_OOM_KILLED);

        auditor.onToolResult(sandbox, "sess-9", "user-9", "run_python_script", result);

        var captor = ArgumentCaptor.forClass(PgSandboxEventRow.class);
        verify(eventStore).insert(captor.capture());
        var row = captor.getValue();
        assertEquals("SUBPROCESS_OOM", row.eventType);
        assertEquals("ERROR", row.severity);
        assertEquals(SandboxFailureCode.SUBPROCESS_OOM_KILLED, row.failureCode);
        assertEquals(137, row.exitCode);
        assertTrue(row.summary.contains("run_python_script"));
    }

    private TestFixture fixture() {
        var provider = mock(AgentSandboxProvider.class);
        var fleetReader = mock(AgentSandboxFleetReader.class);
        var k8s = mock(KubernetesClient.class);
        var ext = mock(AgentSandboxExtensionsClient.class);
        var crClient = mock(AgentSandboxClient.class);
        when(provider.fleetReader()).thenReturn(fleetReader);
        when(provider.providerFleet()).thenReturn(new SandboxFleet());
        when(provider.kubernetesClient()).thenReturn(k8s);
        when(provider.extensionsClient()).thenReturn(ext);
        when(provider.client()).thenReturn(crClient);

        var boundClaim = claim("claim-oom", "sb-oom", "10.0.0.2", Instant.now().minus(30, ChronoUnit.MINUTES),
                Map.of("core-ai/session-id", "sess-1", "core-ai/user-id", "user-1"));
        var systemClaim = claim("claim-system", "sb-sys", "10.0.0.5", Instant.now().minus(20, ChronoUnit.MINUTES),
                Map.of("core-ai/session-id", "discovery", "core-ai/user-id", "system"));
        var orphanCr = directCr("direct-orphan", "10.0.0.3", Instant.now().minus(2, ChronoUnit.HOURS));
        var workspaceCr = workspaceCr("ws-persist-1", "10.0.0.4", Instant.now().minus(3, ChronoUnit.HOURS));
        when(fleetReader.listClaims()).thenReturn(List.of(boundClaim, systemClaim));
        when(fleetReader.listAllSandboxCrs()).thenReturn(List.of(orphanCr, workspaceCr));
        when(fleetReader.listWarmPools()).thenReturn(List.of(warmPool(4, 3)));
        when(k8s.listPods(anyString())).thenReturn(List.of(oomPod("sb-oom", "10.0.0.2")));
        when(k8s.getPod("sb-oom")).thenReturn(Optional.of(oomPod("sb-oom", "10.0.0.2")));
        when(ext.getClaim("claim-oom")).thenReturn(Optional.of(boundClaim));
        when(crClient.getSandbox(anyString())).thenReturn(Optional.empty());

        var bindingStore = mock(SandboxBindingStore.class);
        when(bindingStore.listAllBindings()).thenReturn(List.of(
                new SandboxBindingEntry("sess-1", "claim-oom", ZonedDateTime.now()),
                new SandboxBindingEntry("sess-dead", "claim-gone", ZonedDateTime.now().minusHours(1)),
                new SandboxBindingEntry("sess-dead-2", "claim-gone", ZonedDateTime.now().minusHours(2))));

        var eventStore = mock(SandboxEventStore.class);
        when(eventStore.latestFailureBySandboxIds(any())).thenReturn(Map.of());
        when(eventStore.countFailuresByCodeSince(any())).thenReturn(Map.of(
                SandboxFailureCode.CONTAINER_OOM_KILLED, 2L,
                SandboxFailureCode.SUBPROCESS_OOM_KILLED, 1L));
        when(eventStore.countByEventTypeSince(eq("REPLACED"), any())).thenReturn(4L);

        var snapshotService = mock(SandboxSnapshotService.class);
        when(snapshotService.latestAvailableBySessions(any())).thenReturn(Map.of());
        var manager = new SandboxManager(provider);
        var recorder = new SandboxEventRecorder(eventStore, "agent-sandbox");
        var auditor = new SandboxDiagnosticAuditor(recorder, provider);
        var reconciler = new AdminSandboxReconciler(manager, bindingStore, snapshotService, eventStore, null);
        var service = new AdminSandboxService(manager, bindingStore, snapshotService, eventStore, auditor, reconciler);
        return new TestFixture(service, crClient, ext, k8s, bindingStore, snapshotService, eventStore);
    }

    private AgentSandboxExtensionsClient.SandboxClaim claim(String name, String backingCrName, String ip,
                                                            Instant createdAt, Map<String, String> labels) {
        var claim = new AgentSandboxExtensionsClient.SandboxClaim();
        claim.metadata = new AgentSandboxExtensionsClient.Metadata();
        claim.metadata.name = name;
        claim.metadata.creationTimestamp = createdAt.toString();
        claim.metadata.labels = labels;
        claim.status = new AgentSandboxExtensionsClient.SandboxClaimStatus();
        claim.status.sandbox = new AgentSandboxExtensionsClient.SandboxRef();
        claim.status.sandbox.name = backingCrName;
        claim.status.sandbox.podIPs = new String[]{ip};
        return claim;
    }

    private AgentSandboxClient.SandboxCR directCr(String name, String ip, Instant createdAt) {
        var cr = new AgentSandboxClient.SandboxCR();
        cr.metadata = new AgentSandboxClient.Metadata();
        cr.metadata.name = name;
        cr.metadata.creationTimestamp = createdAt.toString();
        cr.metadata.labels = Map.of("core-ai/component", "sandbox", "core-ai/sandbox-mode", "direct");
        cr.status = new AgentSandboxClient.SandboxStatus();
        cr.status.podIPs = new String[]{ip};
        return cr;
    }

    private AgentSandboxClient.SandboxCR workspaceCr(String name, String ip, Instant createdAt) {
        var cr = new AgentSandboxClient.SandboxCR();
        cr.metadata = new AgentSandboxClient.Metadata();
        cr.metadata.name = name;
        cr.metadata.creationTimestamp = createdAt.toString();
        cr.metadata.labels = Map.of("core-ai/component", "workspace", "core-ai/user-id", "user-2");
        cr.status = new AgentSandboxClient.SandboxStatus();
        cr.status.podIPs = new String[]{ip};
        return cr;
    }

    private AgentSandboxExtensionsClient.SandboxWarmPool warmPool(int desired, int ready) {
        var wp = new AgentSandboxExtensionsClient.SandboxWarmPool();
        wp.spec = new AgentSandboxExtensionsClient.SandboxWarmPoolSpec();
        wp.spec.replicas = desired;
        wp.status = new AgentSandboxExtensionsClient.SandboxWarmPoolStatus();
        wp.status.readyReplicas = ready;
        return wp;
    }

    private KubernetesClient.PodInfo oomPod(String name, String ip) {
        var pod = new KubernetesClient.PodInfo();
        pod.metadata = new KubernetesClient.PodInfo.PodMetadata();
        pod.metadata.name = name;
        pod.status = new KubernetesClient.PodInfo.PodStatus();
        pod.status.phase = "Running";
        pod.status.podIP = ip;
        var cs = new KubernetesPodDetails.ContainerStatus();
        cs.name = "sandbox";
        cs.ready = Boolean.TRUE;
        cs.restartCount = 1;
        cs.lastState = new KubernetesPodDetails.ContainerState();
        cs.lastState.terminated = new KubernetesPodDetails.TerminatedState();
        cs.lastState.terminated.reason = "OOMKilled";
        cs.lastState.terminated.exitCode = 137;
        pod.status.containerStatuses = List.of(cs);
        return pod;
    }

    private record TestFixture(AdminSandboxService service, AgentSandboxClient crClient,
                               AgentSandboxExtensionsClient extClient, KubernetesClient k8s,
                               SandboxBindingStore bindingStore, SandboxSnapshotService snapshotService,
                               SandboxEventStore eventStore) {
    }
}
