package ai.core.server.sandbox;

import ai.core.sandbox.SandboxConfig;
import ai.core.sandbox.SandboxProvider;
import ai.core.sandbox.Sandbox;
import ai.core.sandbox.SandboxStatus;
import ai.core.server.domain.AgentDefinition;
import ai.core.server.domain.AgentSandboxConfig;
import ai.core.server.sandbox.snapshot.SandboxSnapshotService;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * @author stephen
 */
class SandboxServiceLifecycleTest {
    @Test
    void providerBackedServiceRegistersCleanupSchedulerAndShutsItDown() throws Exception {
        var provider = mock(SandboxProvider.class);
        var scheduler = mock(ScheduledExecutorService.class);
        when(scheduler.scheduleAtFixedRate(any(), eq(5L), eq(5L), eq(TimeUnit.MINUTES))).thenReturn(null);
        var service = new SandboxService(provider, enabledConfig(), null, nullDependencies(), scheduler);

        verify(scheduler).scheduleAtFixedRate(any(SandboxCleanupJob.class), eq(5L), eq(5L), eq(TimeUnit.MINUTES));

        service.shutdown();

        verify(scheduler).shutdown();
        verify(scheduler).awaitTermination(5, TimeUnit.SECONDS);
    }

    @Test
    void disabledServiceDoesNotCreateSchedulerAndShutdownIsNoOp() {
        var service = new SandboxService();

        service.shutdown();

        assertFalse(service.isSandboxEnabled(enabledConfig()));
    }

    @Test
    void agentSandboxConfigInheritsUnsetServiceDefaults() {
        var provider = mock(SandboxProvider.class);
        var scheduler = mock(ScheduledExecutorService.class);
        when(scheduler.scheduleAtFixedRate(any(), anyLong(), anyLong(), any())).thenReturn(null);
        var defaultConfig = enabledConfig();
        defaultConfig.timeoutSeconds = 3900;
        defaultConfig.memoryLimitMb = 2048;
        var service = new SandboxService(provider, defaultConfig, null, nullDependencies(), scheduler);

        var definition = new AgentDefinition();
        definition.sandboxConfig = new AgentSandboxConfig();
        definition.sandboxConfig.enabled = Boolean.TRUE;
        definition.sandboxConfig.image = "agent-image";
        definition.sandboxConfig.memoryLimitMb = 1024;

        var effective = service.getEffectiveConfig(definition);

        assertEquals(3900, effective.timeoutSeconds);
        assertEquals(1024, effective.memoryLimitMb);
        assertEquals("agent-image", effective.image);
        assertEquals(Boolean.TRUE, effective.enabled);
    }

    @Test
    void ttlCleanupCapturesDirtySessionSandboxBeforeRelease() {
        var provider = mock(SandboxProvider.class);
        var delegate = mock(Sandbox.class);
        when(delegate.getId()).thenReturn("sandbox-1");
        when(delegate.getStatus()).thenReturn(SandboxStatus.READY);
        when(delegate.ip()).thenReturn("10.0.0.1");
        when(delegate.port()).thenReturn(8080);
        when(delegate.image()).thenReturn("img:latest");
        when(provider.acquire(any(), eq("session-1"), eq("user-1"))).thenReturn(delegate);

        var snapshotService = mock(SandboxSnapshotService.class);
        when(snapshotService.enabled()).thenReturn(Boolean.TRUE);
        when(snapshotService.beginEpoch("session-1")).thenReturn(1L);
        when(snapshotService.restoreLatestWithMetadata("session-1", "user-1", "10.0.0.1", 8080))
                .thenReturn(new SandboxSnapshotService.RestoreResult(
                        SandboxSnapshotService.RestoreOutcome.NONE, null));

        var scheduler = mock(ScheduledExecutorService.class);
        var jobCaptor = ArgumentCaptor.forClass(Runnable.class);
        when(scheduler.scheduleAtFixedRate(jobCaptor.capture(), eq(5L), eq(5L), eq(TimeUnit.MINUTES)))
                .thenReturn(null);
        var config = enabledConfig();
        config.timeoutSeconds = 30;
        var service = new SandboxService(provider, config, null,
                new SandboxServiceDependencies(snapshotService, null, null, null), scheduler);

        var sandbox = (LazySandbox) service.createSessionSandbox(config, "session-1", "user-1", null);
        sandbox.uploadFile("/tmp/changed.txt", "changed".getBytes(StandardCharsets.UTF_8));
        service.sandboxManager().getActiveSandboxes().get(0).lastAccessAt = Instant.now().minusSeconds(60);

        jobCaptor.getValue().run();

        verify(snapshotService).captureBeforeRelease(
                "session-1", "user-1", 1L,
                new SandboxSnapshotService.CaptureTarget("sandbox-1", "10.0.0.1", 8080, "img:latest"));
        verify(provider).release(same(delegate));
    }

    @Test
    void invalidatingSandboxBindingMakesLegacyMappingUnavailableToNextRebuild() {
        var binding = new AtomicReference<>("legacy-sandbox");
        var store = mock(SandboxBindingStore.class);
        when(store.getBinding("legacy-session")).thenAnswer(invocation -> binding.get());
        doAnswer(invocation -> {
            binding.set(null);
            return null;
        }).when(store).deleteBindingStrict("legacy-session");
        var service = new SandboxService((SandboxSnapshotService) null, null, null, null, store);

        assertEquals("legacy-sandbox", service.getSandboxId("legacy-session"));
        service.invalidateSandboxBinding("legacy-session");

        assertNull(service.getSandboxId("legacy-session"));
        verify(store).deleteBindingStrict("legacy-session");
    }

    @Test
    void invalidatingSandboxBindingPropagatesStoreDeletionFailure() {
        var store = mock(SandboxBindingStore.class);
        doThrow(new IllegalStateException("store down")).when(store).deleteBindingStrict("legacy-session");
        var service = new SandboxService((SandboxSnapshotService) null, null, null, null, store);

        assertThrows(IllegalStateException.class,
                () -> service.invalidateSandboxBinding("legacy-session"));
    }

    @Test
    void reattachAdoptsNewSnapshotEpochWithoutRestore() {
        var provider = mock(SandboxProvider.class);
        var attached = readySandbox("sandbox-1");
        when(provider.attach(eq("sandbox-1"), any(), eq("session-1"), eq("user-1")))
                .thenReturn(java.util.Optional.of(attached));
        var snapshotService = mock(SandboxSnapshotService.class);
        when(snapshotService.beginEpoch("session-1")).thenReturn(7L);
        var scheduler = mock(ScheduledExecutorService.class);
        when(scheduler.scheduleAtFixedRate(any(), anyLong(), anyLong(), any())).thenReturn(null);
        var service = new SandboxService(provider, enabledConfig(), null,
                new SandboxServiceDependencies(snapshotService, null, null, null), scheduler);

        var result = (LazySandbox) service.reattachOrCreateSandbox(
                "sandbox-1", enabledConfig(), "session-1", "user-1", null);

        assertEquals(7L, result.snapshotEpoch());
        assertTrue(result.snapshotCaptureEligible());
        verify(snapshotService).beginEpoch("session-1");
        verify(snapshotService, never()).restoreLatestWithMetadata(any(), any(), any(), anyInt());
    }

    @Test
    void reattachSurvivesSnapshotEpochAllocationFailure() {
        var provider = mock(SandboxProvider.class);
        var attached = readySandbox("sandbox-1");
        when(provider.attach(eq("sandbox-1"), any(), eq("session-1"), eq("user-1")))
                .thenReturn(java.util.Optional.of(attached));
        var snapshotService = mock(SandboxSnapshotService.class);
        when(snapshotService.beginEpoch("session-1"))
                .thenThrow(new IllegalStateException("database unavailable"));
        var scheduler = mock(ScheduledExecutorService.class);
        when(scheduler.scheduleAtFixedRate(any(), anyLong(), anyLong(), any())).thenReturn(null);
        var service = new SandboxService(provider, enabledConfig(), null,
                new SandboxServiceDependencies(snapshotService, null, null, null), scheduler);

        var result = (LazySandbox) service.reattachOrCreateSandbox(
                "sandbox-1", enabledConfig(), "session-1", "user-1", null);

        assertEquals(0L, result.snapshotEpoch());
        assertFalse(result.snapshotCaptureEligible());
    }

    @Test
    void recreatingASessionSandboxReleasesTheReplacedSandbox() {
        var provider = mock(SandboxProvider.class);
        var first = readySandbox("sandbox-1");
        var second = readySandbox("sandbox-2");
        when(provider.acquire(any(), eq("session-1"), eq("user-1"))).thenReturn(first, second);
        var scheduler = mock(ScheduledExecutorService.class);
        when(scheduler.scheduleAtFixedRate(any(), anyLong(), anyLong(), any())).thenReturn(null);
        var service = new SandboxService(provider, enabledConfig(), null, nullDependencies(), scheduler);

        var initial = (LazySandbox) service.createSessionSandbox(enabledConfig(), "session-1", "user-1", null);
        initial.ensureReady();
        var replacement = (LazySandbox) service.createSessionSandbox(enabledConfig(), "session-1", "user-1", null);

        // dropping the previous entry without releasing it leaks the sandbox until its own TTL
        verify(provider).release(same(first));
        assertSame(replacement, service.getSandbox("session-1"));
    }

    @Test
    void reattachingTheSameSandboxDoesNotReleaseIt() {
        var provider = mock(SandboxProvider.class);
        var attached = readySandbox("sandbox-1");
        when(provider.attach(eq("sandbox-1"), any(), eq("session-1"), eq("user-1")))
                .thenReturn(java.util.Optional.of(attached));
        var scheduler = mock(ScheduledExecutorService.class);
        when(scheduler.scheduleAtFixedRate(any(), anyLong(), anyLong(), any())).thenReturn(null);
        var service = new SandboxService(provider, enabledConfig(), null, nullDependencies(), scheduler);

        service.reattachOrCreateSandbox("sandbox-1", enabledConfig(), "session-1", "user-1", null);
        service.reattachOrCreateSandbox("sandbox-1", enabledConfig(), "session-1", "user-1", null);

        verify(provider, never()).release(any());
    }

    @Test
    void shutdownDetachesWithoutDeletingRemoteSandboxWhenProviderPreservesAcrossRestart() {
        var provider = mock(SandboxProvider.class);
        when(provider.preservesAcrossServerRestart()).thenReturn(Boolean.TRUE);
        var delegate = readySandbox("claim-1");
        when(provider.acquire(any(), eq("session-1"), eq("user-1"))).thenReturn(delegate);
        var scheduler = mock(ScheduledExecutorService.class);
        when(scheduler.scheduleAtFixedRate(any(), anyLong(), anyLong(), any())).thenReturn(null);
        var service = new SandboxService(provider, enabledConfig(), null, nullDependencies(), scheduler);

        var lazy = (LazySandbox) service.createSessionSandbox(enabledConfig(), "session-1", "user-1", null);
        lazy.ensureReady();

        service.shutdown();

        verify(provider, never()).release(any());
        verify(delegate).close();
    }

    @Test
    void shutdownReleasesSandboxWhenProviderDoesNotPreserveAcrossRestart() {
        var provider = mock(SandboxProvider.class);
        when(provider.preservesAcrossServerRestart()).thenReturn(Boolean.FALSE);
        var delegate = readySandbox("docker-1");
        when(provider.acquire(any(), eq("session-1"), eq("user-1"))).thenReturn(delegate);
        var scheduler = mock(ScheduledExecutorService.class);
        when(scheduler.scheduleAtFixedRate(any(), anyLong(), anyLong(), any())).thenReturn(null);
        var service = new SandboxService(provider, enabledConfig(), null, nullDependencies(), scheduler);

        var lazy = (LazySandbox) service.createSessionSandbox(enabledConfig(), "session-1", "user-1", null);
        lazy.ensureReady();

        service.shutdown();

        verify(provider).release(same(delegate));
    }

    private Sandbox readySandbox(String id) {
        var sandbox = mock(Sandbox.class);
        when(sandbox.getId()).thenReturn(id);
        when(sandbox.getStatus()).thenReturn(SandboxStatus.READY);
        return sandbox;
    }

    private SandboxConfig enabledConfig() {
        var config = new SandboxConfig();
        config.enabled = Boolean.TRUE;
        return config;
    }

    private SandboxServiceDependencies nullDependencies() {
        return new SandboxServiceDependencies(null, null, null, null);
    }
}
