package ai.core.server.sandbox.snapshot;

import ai.core.server.blob.ObjectStorageService;
import ai.core.server.sandbox.admin.SandboxDiagnosticAuditor;
import ai.core.server.settings.SandboxSnapshotSettingsService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.ZonedDateTime;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class SandboxSnapshotServiceTest {
    private SandboxSnapshotService service;
    private SandboxSnapshotStore snapshotStore;
    private SandboxEpochStore epochStore;
    private ObjectStorageService storage;
    private SandboxSnapshotClient client;
    private SandboxSnapshotPolicy policy;
    private SandboxSnapshotSettingsService settings;

    @BeforeEach
    void setUp() {
        service = new SandboxSnapshotService();
        snapshotStore = mock(SandboxSnapshotStore.class);
        epochStore = mock(SandboxEpochStore.class);
        storage = mock(ObjectStorageService.class);
        client = mock(SandboxSnapshotClient.class);
        service.snapshotStore = snapshotStore;
        service.epochStore = epochStore;
        service.client = client;
        policy = mock(SandboxSnapshotPolicy.class);
        when(policy.decision()).thenReturn(decision(true, storage));
        when(policy.status()).thenReturn(new SandboxSnapshotPolicy.Status(true, true, true, true));
        service.policy = policy;
        settings = mock(SandboxSnapshotSettingsService.class);
        when(settings.retentionDays()).thenReturn(14);
        service.settings = settings;
        service.configure("sandbox-snapshots", "sandbox-snapshots");
    }

    private SandboxSnapshotPolicy.Decision decision(boolean effective, ObjectStorageService selectedStorage) {
        var ready = selectedStorage != null;
        return new SandboxSnapshotPolicy.Decision(
                new SandboxSnapshotPolicy.Status(effective, effective, ready, effective && ready),
                selectedStorage);
    }

    private SandboxEpochDoc epochDoc(long epoch) {
        var doc = new SandboxEpochDoc();
        doc.id = "s1";
        doc.epoch = epoch;
        doc.updatedAt = ZonedDateTime.now();
        return doc;
    }

    private SandboxSnapshotDoc availableDoc(String runtimeVersion) {
        var doc = new SandboxSnapshotDoc();
        doc.id = "snap1";
        doc.sessionId = "s1";
        doc.userId = "u1";
        doc.epoch = 3L;
        doc.status = SandboxSnapshotDoc.STATUS_AVAILABLE;
        doc.blobKey = "u1/s1/snap1.tar.gz";
        doc.sha256 = "0".repeat(64);
        doc.runtimeVersion = runtimeVersion;
        doc.createdAt = ZonedDateTime.now().minusHours(1);
        doc.expiresAt = ZonedDateTime.now().plusDays(13);
        return doc;
    }

    @Test
    void beginEpochInsertsOnFirstUse() {
        when(epochStore.get("s1")).thenReturn(Optional.empty());
        when(epochStore.insertIfAbsent(any(SandboxEpochDoc.class))).thenReturn(Boolean.TRUE);

        var epoch = service.beginEpoch("s1");

        assertEquals(1, epoch);
        verify(epochStore).insertIfAbsent(any(SandboxEpochDoc.class));
    }

    @Test
    void beginEpochIncrementsExisting() {
        when(epochStore.get("s1")).thenReturn(Optional.of(epochDoc(4)));
        when(epochStore.compareAndIncrement("s1", 4L, 5L)).thenReturn(Boolean.TRUE);

        assertEquals(5, service.beginEpoch("s1"));
        verify(epochStore, never()).insertIfAbsent(any(SandboxEpochDoc.class));
    }

    @Test
    void concurrentBeginEpochAllocatesDistinctOwners() throws Exception {
        var storedEpoch = new AtomicLong(4);
        var firstReads = new CountDownLatch(2);
        when(epochStore.get("s1")).thenAnswer(invocation -> {
            firstReads.countDown();
            assertTrue(firstReads.await(5, TimeUnit.SECONDS));
            return Optional.of(epochDoc(storedEpoch.get()));
        });
        when(epochStore.compareAndIncrement(eq("s1"), anyLong(), anyLong())).thenAnswer(invocation -> {
            long expected = invocation.getArgument(1);
            long next = invocation.getArgument(2);
            return storedEpoch.compareAndSet(expected, next);
        });
        // the two calls must rendezvous on the latch: the shared ForkJoinPool can run them one after the other
        try (var pool = Executors.newFixedThreadPool(2)) {
            var first = CompletableFuture.supplyAsync(() -> service.beginEpoch("s1"), pool);
            var second = CompletableFuture.supplyAsync(() -> service.beginEpoch("s1"), pool);
            var firstEpoch = first.get(5, TimeUnit.SECONDS);
            var secondEpoch = second.get(5, TimeUnit.SECONDS);

            assertNotEquals(firstEpoch, secondEpoch);
            assertEquals(Set.of(5L, 6L), Set.of(firstEpoch, secondEpoch));
        }
    }

    @Test
    void beginEpochReturnsZeroWithoutWritingWhenPolicyIsInactive() {
        when(policy.decision()).thenReturn(decision(false, storage));

        assertEquals(0, service.beginEpoch("s1"));

        verify(epochStore, never()).compareAndIncrement(anyString(), anyLong(), anyLong());
        verify(epochStore, never()).insertIfAbsent(any(SandboxEpochDoc.class));
    }

    @Test
    void restoreReturnsNoneWithoutSnapshot() {
        when(snapshotStore.findLatestAvailable("s1")).thenReturn(null);

        assertEquals(SandboxSnapshotService.RestoreOutcome.NONE, service.restoreLatest("s1", "u1", "10.0.0.1", 8080));
    }

    @Test
    void restoreReturnsNoneWithoutLookupOrRuntimeCallsWhenPolicyIsInactive() {
        when(policy.decision()).thenReturn(decision(false, storage));

        assertEquals(SandboxSnapshotService.RestoreOutcome.NONE, service.restoreLatest("s1", "u1", "10.0.0.1", 8080));

        verify(snapshotStore, never()).findLatestAvailable(anyString());
        verify(client, never()).fetchRuntimeVersion(anyString(), anyInt());
        verify(client, never()).restore(anyString(), anyInt(), any(Path.class), anyString());
    }

    @Test
    void restoreReturnsNoneOnUserMismatch() {
        when(snapshotStore.findLatestAvailable("s1")).thenReturn(availableDoc("1.0.27"));

        assertEquals(SandboxSnapshotService.RestoreOutcome.NONE, service.restoreLatest("s1", "other-user", "10.0.0.1", 8080));
    }

    @Test
    void restoreReturnsNoneOnRuntimeMajorMismatch() {
        when(snapshotStore.findLatestAvailable("s1")).thenReturn(availableDoc("1.0.27"));
        when(client.fetchRuntimeVersion("10.0.0.1", 8080)).thenReturn("2.0.0");

        assertEquals(SandboxSnapshotService.RestoreOutcome.NONE, service.restoreLatest("s1", "u1", "10.0.0.1", 8080));
    }

    @Test
    void restoreDegradesAfterTwoFailedAttempts() {
        var doc = availableDoc("1.0.27");
        when(snapshotStore.findLatestAvailable("s1")).thenReturn(doc);
        when(client.fetchRuntimeVersion("10.0.0.1", 8080)).thenReturn("1.0.30");
        doThrow(new RuntimeException("blob down"))
            .when(storage).downloadObjectToFile(anyString(), anyString(), any(Path.class));

        assertEquals(SandboxSnapshotService.RestoreOutcome.DEGRADED, service.restoreLatest("s1", "u1", "10.0.0.1", 8080));
    }

    @Test
    void captureAbandonsWhenEpochMovedOn() throws Exception {
        var result = new SandboxSnapshotClient.CaptureResult("0".repeat(64), 10, 1, "1.0.27");
        when(client.capture(anyString(), anyInt(), any(Path.class))).thenAnswer(inv -> {
            Files.writeString(inv.getArgument(2), "x");
            return result;
        });
        when(epochStore.get("s1")).thenReturn(Optional.of(epochDoc(7)));

        service.captureBeforeRelease("s1", "u1", 5, "10.0.0.1", 8080, "img:latest");

        var inserted = ArgumentCaptor.forClass(SandboxSnapshotDoc.class);
        verify(snapshotStore).insert(inserted.capture());
        verify(snapshotStore, never()).markAvailable(anyString());
        verify(snapshotStore).tombstone(inserted.getValue().id);
    }

    @Test
    void captureSkipsWhenPolicyIsInactive() {
        when(policy.decision()).thenReturn(decision(false, storage));

        service.captureBeforeRelease("s1", "u1", 5, "10.0.0.1", 8080, "img:latest");

        verify(snapshotStore, never()).insert(any(SandboxSnapshotDoc.class));
    }

    @Test
    void captureSkipsUnsafeZeroEpoch() {
        service.captureBeforeRelease("s1", "u1", 0, "10.0.0.1", 8080, "img:latest");

        verify(client, never()).capture(anyString(), anyInt(), any(Path.class));
    }

    @Test
    void cleanupRunsWhenCaptureAndRestoreAreDisabled() {
        var expired = availableDoc("1.0.27");
        expired.expiresAt = ZonedDateTime.now().minusMinutes(1);
        when(policy.decision()).thenReturn(decision(false, storage));
        when(snapshotStore.listExpired(any(ZonedDateTime.class), eq(100))).thenReturn(List.of(expired));

        assertEquals(1, service.cleanupExpired());
        verify(storage).deleteObject("sandbox-snapshots", expired.blobKey);
        verify(snapshotStore).delete(expired.id);
    }

    @Test
    void cleanupSkipsWhenStorageIsUnavailable() {
        when(policy.decision()).thenReturn(decision(false, null));

        assertEquals(0, service.cleanupExpired());
        verify(snapshotStore, never()).listExpired(any(), anyInt());
    }

    @Test
    void deleteForSessionRunsWhenFeatureIsDisabled() {
        var doc = availableDoc("1.0.27");
        when(policy.decision()).thenReturn(decision(false, storage));
        when(snapshotStore.listBySession("s1")).thenReturn(List.of(doc));

        service.deleteForSession("s1");

        verify(storage).deleteObject("sandbox-snapshots", doc.blobKey);
        verify(snapshotStore).delete(doc.id);
    }

    @Test
    void captureMarksAvailableAndDeletesPreviousGeneration() {
        var result = new SandboxSnapshotClient.CaptureResult("0".repeat(64), 10, 1, "1.0.27");
        when(client.capture(anyString(), anyInt(), any(Path.class))).thenAnswer(inv -> {
            Files.writeString(inv.getArgument(2), "x");
            return result;
        });
        when(epochStore.get("s1")).thenReturn(Optional.of(epochDoc(5)));
        when(snapshotStore.markAvailable(anyString())).thenReturn(Boolean.TRUE);
        var oldDoc = availableDoc("1.0.27");
        oldDoc.id = "old-snap";
        oldDoc.blobKey = "u1/s1/old-snap.tar.gz";
        when(snapshotStore.listBySession("s1")).thenReturn(List.of(oldDoc));

        service.captureBeforeRelease("s1", "u1", 5, "10.0.0.1", 8080, "img:latest");

        var inserted = ArgumentCaptor.forClass(SandboxSnapshotDoc.class);
        verify(snapshotStore).insert(inserted.capture());
        verify(storage).uploadObject(eq("sandbox-snapshots"), argThat(key -> key.startsWith("u1/s1/") && key.endsWith(".tar.gz")), any(Path.class));
        verify(snapshotStore).markAvailable(inserted.getValue().id);
        verify(storage).deleteObject("sandbox-snapshots", "u1/s1/old-snap.tar.gz");
        verify(snapshotStore).delete("old-snap");
    }

    @Test
    void captureUsesCurrentRetentionForEachNewSnapshot() {
        when(settings.retentionDays()).thenReturn(30, 7);
        var result = new SandboxSnapshotClient.CaptureResult("0".repeat(64), 10, 1, "1.0.27");
        when(client.capture(anyString(), anyInt(), any(Path.class))).thenAnswer(inv -> {
            Files.writeString(inv.getArgument(2), "x");
            return result;
        });
        when(epochStore.get("s1")).thenReturn(Optional.of(epochDoc(5)));
        when(snapshotStore.markAvailable(anyString())).thenReturn(Boolean.TRUE);

        service.captureBeforeRelease("s1", "u1", 5, "10.0.0.1", 8080, "img:latest");
        service.captureBeforeRelease("s1", "u1", 5, "10.0.0.1", 8080, "img:latest");

        var captured = ArgumentCaptor.forClass(SandboxSnapshotDoc.class);
        verify(snapshotStore, times(2)).insert(captured.capture());
        var first = captured.getAllValues().getFirst();
        var second = captured.getAllValues().getLast();
        assertEquals(first.createdAt.plusDays(30), first.expiresAt);
        assertEquals(second.createdAt.plusDays(7), second.expiresAt);
    }

    @Test
    void restoreUsesStoredExpiryAfterRetentionChanges() throws Exception {
        var content = "snapshot-bytes".getBytes(StandardCharsets.UTF_8);
        var sha = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
        var doc = availableDoc("1.0.27");
        doc.createdAt = ZonedDateTime.now().minusDays(10);
        when(settings.retentionDays()).thenReturn(1);
        doc.sha256 = sha;
        when(snapshotStore.findLatestAvailable("s1")).thenReturn(doc);
        when(client.fetchRuntimeVersion("10.0.0.1", 8080)).thenReturn("1.0.30");
        doAnswer(inv -> {
            Files.write(inv.getArgument(2), content);
            return null;
        }).when(storage).downloadObjectToFile(anyString(), anyString(), any(Path.class));

        var result = service.restoreLatestWithMetadata("s1", "u1", "10.0.0.1", 8080);
        assertEquals(SandboxSnapshotService.RestoreOutcome.RESTORED, result.outcome());
        assertEquals(doc.createdAt, result.snapshotCreatedAt());
        verify(client).restore(eq("10.0.0.1"), eq(8080), any(Path.class), eq(sha));
        verify(settings, never()).retentionDays();
    }

    @Test
    void restoreDegradesOnShaMismatch() {
        var doc = availableDoc("1.0.27");
        when(snapshotStore.findLatestAvailable("s1")).thenReturn(doc);
        when(client.fetchRuntimeVersion("10.0.0.1", 8080)).thenReturn("1.0.30");
        doAnswer(inv -> {
            Files.writeString(inv.getArgument(2), "corrupted");
            return null;
        }).when(storage).downloadObjectToFile(anyString(), anyString(), any(Path.class));

        assertEquals(SandboxSnapshotService.RestoreOutcome.DEGRADED, service.restoreLatest("s1", "u1", "10.0.0.1", 8080));
        verify(client, never()).restore(anyString(), anyInt(), any(Path.class), anyString());
    }

    @Test
    void captureFailureTombstonesUploadingRowAndAuditsRealSandboxId() {
        var auditor = mock(SandboxDiagnosticAuditor.class);
        service.auditor = auditor;
        var result = new SandboxSnapshotClient.CaptureResult("0".repeat(64), 300_000_000L, 1500, "1.0.64");
        when(client.capture(anyString(), anyInt(), any(Path.class))).thenAnswer(inv -> {
            Files.writeString(inv.getArgument(2), "x");
            return result;
        });
        doThrow(new RuntimeException("upload failed: status=413"))
                .when(storage).uploadObject(anyString(), anyString(), any(Path.class));

        var target = new SandboxSnapshotService.CaptureTarget("claim-abc123", "10.0.0.1", 8080, "img:latest");
        assertFalse(service.captureBeforeRelease("s1", "u1", 5, target));

        var inserted = ArgumentCaptor.forClass(SandboxSnapshotDoc.class);
        verify(snapshotStore).insert(inserted.capture());
        verify(snapshotStore).tombstone(inserted.getValue().id);
        verify(snapshotStore, never()).markAvailable(anyString());
        verify(auditor).onSnapshotFailed("claim-abc123", "s1", "u1", "upload failed: status=413");
    }
}
