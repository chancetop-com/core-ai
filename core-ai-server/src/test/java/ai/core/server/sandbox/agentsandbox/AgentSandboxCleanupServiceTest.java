package ai.core.server.sandbox.agentsandbox;

import ai.core.server.sandbox.kubernetes.KubernetesClient;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * @author xander
 */
class AgentSandboxCleanupServiceTest {
    private final AgentSandboxClient client = mock(AgentSandboxClient.class);
    private final AgentSandboxExtensionsClient extensionsClient = mock(AgentSandboxExtensionsClient.class);
    private final KubernetesClient kubernetesClient = mock(KubernetesClient.class);

    @Test
    void skipsWarmPoolOwnedSandboxCrEvenWhenCreationTimestampIsOld() {
        var ownedCr = sandboxCr("warm-pod-1", Instant.now().minus(2, ChronoUnit.HOURS), null,
                Map.of("core-ai/component", "sandbox"), List.of(ownerRef("SandboxWarmPool", "core-ai-sandbox")));
        when(extensionsClient.listClaims("core-ai/component=sandbox")).thenReturn(List.of());
        when(client.listSandboxes("core-ai/component=sandbox")).thenReturn(List.of(ownedCr));

        cleanupService().cleanupExpiredSandboxes(1800);

        verify(client, never()).deleteSandbox("warm-pod-1");
        verify(kubernetesClient, never()).deleteService("svc-warm-pod-1");
    }

    @Test
    void skipsNonDirectModeSandboxCr() {
        var nonDirectCr = sandboxCr("pool-cr-1", Instant.now().minus(2, ChronoUnit.HOURS), null,
                Map.of("core-ai/component", "sandbox", "core-ai/sandbox-mode", "warm-pool"), null);
        when(extensionsClient.listClaims("core-ai/component=sandbox")).thenReturn(List.of());
        when(client.listSandboxes("core-ai/component=sandbox")).thenReturn(List.of(nonDirectCr));

        cleanupService().cleanupExpiredSandboxes(1800);

        verify(client, never()).deleteSandbox("pool-cr-1");
    }

    @Test
    void deletesExpiredDirectSandboxCrAndKeepsRenewedOne() {
        var expiredDirect = sandboxCr("core-ai-sandbox-expired", Instant.now().minus(2, ChronoUnit.HOURS),
                Instant.now().minus(5, ChronoUnit.MINUTES),
                Map.of("core-ai/component", "sandbox", "core-ai/sandbox-mode", "direct"), null);
        var activeDirect = sandboxCr("core-ai-sandbox-active", Instant.now().minus(2, ChronoUnit.HOURS),
                Instant.now().plus(30, ChronoUnit.MINUTES),
                Map.of("core-ai/component", "sandbox", "core-ai/sandbox-mode", "direct"), null);
        when(extensionsClient.listClaims("core-ai/component=sandbox")).thenReturn(List.of());
        when(client.listSandboxes("core-ai/component=sandbox")).thenReturn(List.of(expiredDirect, activeDirect));

        cleanupService().cleanupExpiredSandboxes(1800);

        verify(kubernetesClient).deleteService("svc-core-ai-sandbox-expired");
        verify(client).deleteSandbox("core-ai-sandbox-expired");
        verify(client, never()).deleteSandbox("core-ai-sandbox-active");
    }

    @Test
    void deletesExpiredClaimAndKeepsRenewedClaim() {
        var expiredClaim = claim("claim-expired", Instant.now().minus(2, ChronoUnit.HOURS),
                Instant.now().minus(1, ChronoUnit.MINUTES));
        var activeClaim = claim("claim-active", Instant.now().minus(2, ChronoUnit.HOURS),
                Instant.now().plus(20, ChronoUnit.MINUTES));
        when(extensionsClient.listClaims("core-ai/component=sandbox")).thenReturn(List.of(expiredClaim, activeClaim));
        when(client.listSandboxes("core-ai/component=sandbox")).thenReturn(List.of());

        cleanupService().cleanupExpiredSandboxes(1800);

        verify(kubernetesClient).deleteService("svc-claim-expired");
        verify(extensionsClient).deleteClaim("claim-expired");
        verify(extensionsClient, never()).deleteClaim("claim-active");
    }

    private AgentSandboxCleanupService cleanupService() {
        return new AgentSandboxCleanupService(client, extensionsClient, kubernetesClient);
    }

    private AgentSandboxClient.SandboxCR sandboxCr(String name, Instant createdAt, Instant shutdownTime,
                                                   Map<String, String> labels,
                                                   List<AgentSandboxClient.OwnerReference> owners) {
        var cr = new AgentSandboxClient.SandboxCR();
        cr.metadata = new AgentSandboxClient.Metadata();
        cr.metadata.name = name;
        cr.metadata.creationTimestamp = createdAt.toString();
        cr.metadata.labels = labels;
        cr.metadata.ownerReferences = owners;
        cr.spec = new AgentSandboxClient.SandboxSpec();
        if (shutdownTime != null) {
            cr.spec.shutdownTime = shutdownTime.toString();
        }
        return cr;
    }

    private AgentSandboxClient.OwnerReference ownerRef(String kind, String name) {
        var ref = new AgentSandboxClient.OwnerReference();
        ref.apiVersion = "extensions.agents.x-k8s.io/v1alpha1";
        ref.kind = kind;
        ref.name = name;
        ref.uid = "owner-uid-1";
        return ref;
    }

    private AgentSandboxExtensionsClient.SandboxClaim claim(String name, Instant createdAt, Instant shutdownTime) {
        var claim = new AgentSandboxExtensionsClient.SandboxClaim();
        claim.metadata = new AgentSandboxExtensionsClient.Metadata();
        claim.metadata.name = name;
        claim.metadata.creationTimestamp = createdAt.toString();
        claim.spec = new AgentSandboxExtensionsClient.SandboxClaimSpec();
        claim.spec.lifecycle = new AgentSandboxExtensionsClient.Lifecycle();
        claim.spec.lifecycle.shutdownTime = shutdownTime.toString();
        return claim;
    }
}
