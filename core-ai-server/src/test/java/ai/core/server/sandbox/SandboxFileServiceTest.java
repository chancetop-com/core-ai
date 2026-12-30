package ai.core.server.sandbox;

import ai.core.sandbox.Sandbox;
import ai.core.sandbox.SandboxConfig;
import ai.core.sandbox.SandboxProvider;
import ai.core.sandbox.SandboxStatus;
import ai.core.server.blob.ObjectStorageService;
import ai.core.server.blob.ObjectStorageServiceResolver;
import ai.core.server.domain.SessionAttachmentRef;
import ai.core.server.domain.SessionAttachmentRefRepository;
import ai.core.server.sandbox.snapshot.SandboxSnapshotService;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.ZonedDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class SandboxFileServiceTest {
    private SandboxService service;

    @AfterEach
    void shutdownService() {
        if (service != null) service.shutdown();
    }

    @Test
    void persistsVerifiedReferenceAfterSandboxUploadSucceeds() {
        var fixture = fixture();
        var bytes = "sheet".getBytes(StandardCharsets.UTF_8);
        when(fixture.storage.headObject("sandbox", "uploads/object.xlsx"))
                .thenReturn(new ObjectStorageService.ObjectMetadata(
                        5L, "etag-1", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", "now"));
        when(fixture.storage.downloadObject("sandbox", "uploads/object.xlsx")).thenReturn(bytes);

        service.uploadFiles("session-1", "user-1", List.of(new PendingFile(
                "metrics.xlsx", "sandbox", "uploads/object.xlsx",
                "application/octet-stream")));

        assertArrayEquals(bytes, fixture.uploads.get("/tmp/metrics.xlsx"));
        var captor = ArgumentCaptor.forClass(SessionAttachmentRef.class);
        verify(fixture.repository).insert(captor.capture());
        var reference = captor.getValue();
        assertEquals("session-1", reference.sessionId);
        assertEquals("user-1", reference.userId);
        assertEquals(SessionAttachmentRef.KIND_SANDBOX, reference.kind);
        assertEquals("/tmp/metrics.xlsx", reference.targetPath);
        assertEquals("sandbox", reference.container);
        assertEquals("uploads/object.xlsx", reference.blobName);
        assertEquals("etag-1", reference.sourceETag);
        assertEquals(5L, reference.sourceSizeBytes);
        assertEquals("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", reference.contentType);
    }

    @Test
    void failedDownloadDoesNotPersistReference() {
        var fixture = fixture();
        when(fixture.storage.headObject("sandbox", "uploads/missing.xlsx"))
                .thenReturn(new ObjectStorageService.ObjectMetadata(5L, "etag-1", "application/octet-stream", "now"));
        when(fixture.storage.downloadObject("sandbox", "uploads/missing.xlsx"))
                .thenThrow(new IllegalStateException("missing"));

        assertThrows(IllegalStateException.class, () -> service.uploadFiles(
                "session-1", "user-1",
                List.of(new PendingFile("missing.xlsx", "sandbox", "uploads/missing.xlsx", "application/octet-stream"))));

        verify(fixture.repository, never()).insert(any());
    }

    @Test
    void rejectsUnexpectedContainerAndBlobPrefixBeforeStorageRead() {
        var fixture = fixture();

        assertThrows(IllegalArgumentException.class, () -> service.uploadFiles(
                "session-1", "user-1",
                List.of(new PendingFile("secret.xlsx", "other", "uploads/object.xlsx", "application/octet-stream"))));
        assertThrows(IllegalArgumentException.class, () -> service.uploadFiles(
                "session-1", "user-1",
                List.of(new PendingFile("secret.xlsx", "sandbox", "private/object.xlsx", "application/octet-stream"))));

        verify(fixture.storage, never()).headObject(any(), any());
        verify(fixture.repository, never()).insert(any());
        verify(fixture.provider, never()).acquire(any(), any(), any());
    }

    @Test
    void rehydratesNewestReferencePerTargetAndContinuesAfterFailure() {
        var fixture = fixture();
        var newest = reference("new", "report.xlsx", "/tmp/report.xlsx", "uploads/new.xlsx", 1);
        var older = reference("old", "report.xlsx", "/tmp/report.xlsx", "uploads/old.xlsx", 2);
        var missing = reference("missing", "missing.csv", "/tmp/missing.csv", "uploads/missing.csv", 3);
        when(fixture.repository.findSandboxAttachments("session-1", "user-1"))
                .thenReturn(List.of(newest, older, missing));
        var bytes = "new".getBytes(StandardCharsets.UTF_8);
        when(fixture.storage.headObject("sandbox", "uploads/new.xlsx"))
                .thenReturn(new ObjectStorageService.ObjectMetadata(3L, "etag-new", "application/octet-stream", "now"));
        when(fixture.storage.headObject("sandbox", "uploads/missing.csv"))
                .thenReturn(new ObjectStorageService.ObjectMetadata(3L, "etag-missing", "text/csv", "now"));
        when(fixture.storage.downloadObject("sandbox", "uploads/new.xlsx")).thenReturn(bytes);
        when(fixture.storage.downloadObject("sandbox", "uploads/missing.csv"))
                .thenThrow(new IllegalStateException("gone"));

        service.ensureSandboxReady("session-1");

        assertEquals("new", new String(fixture.uploads.get("/tmp/report.xlsx"), StandardCharsets.UTF_8));
        verify(fixture.storage, never()).downloadObject("sandbox", "uploads/old.xlsx");
        verify(fixture.storage).downloadObject("sandbox", "uploads/missing.csv");
    }

    @Test
    @SuppressFBWarnings("NAB_NEEDLESS_BOOLEAN_CONSTANT_CONVERSION")
    void restoredSnapshotOnlyRehydratesAttachmentsNewerThanSnapshot() {
        var snapshotService = mock(SandboxSnapshotService.class);
        when(snapshotService.enabled()).thenReturn(true);
        var snapshotCreatedAt = ZonedDateTime.now().minusMinutes(2);
        when(snapshotService.restoreLatestWithMetadata("session-1", "user-1", null, 0))
                .thenReturn(new SandboxSnapshotService.RestoreResult(
                        SandboxSnapshotService.RestoreOutcome.RESTORED, snapshotCreatedAt));
        var fixture = fixture(snapshotService);
        var covered = reference("covered", "covered.xlsx", "/tmp/covered.xlsx", "uploads/covered.xlsx", 3);
        var newer = reference("newer", "newer.xlsx", "/tmp/newer.xlsx", "uploads/newer.xlsx", 1);
        when(fixture.repository.findSandboxAttachments("session-1", "user-1"))
                .thenReturn(List.of(newer, covered));
        when(fixture.storage.headObject("sandbox", "uploads/newer.xlsx"))
                .thenReturn(new ObjectStorageService.ObjectMetadata(3L, "etag-newer", "application/octet-stream", "now"));
        when(fixture.storage.downloadObject("sandbox", "uploads/newer.xlsx"))
                .thenReturn("new".getBytes(StandardCharsets.UTF_8));

        service.ensureSandboxReady("session-1");

        verify(fixture.storage, never()).downloadObject("sandbox", "uploads/covered.xlsx");
        assertEquals("new", new String(fixture.uploads.get("/tmp/newer.xlsx"), StandardCharsets.UTF_8));
    }

    @Test
    void changedSourceObjectIsNotRestored() {
        var fixture = fixture();
        var reference = reference("changed", "report.xlsx", "/tmp/report.xlsx", "uploads/report.xlsx", 1);
        when(fixture.repository.findSandboxAttachments("session-1", "user-1")).thenReturn(List.of(reference));
        when(fixture.storage.headObject("sandbox", "uploads/report.xlsx"))
                .thenReturn(new ObjectStorageService.ObjectMetadata(3L, "different-etag", "application/octet-stream", "now"));

        service.ensureSandboxReady("session-1");

        verify(fixture.storage, never()).downloadObject("sandbox", "uploads/report.xlsx");
        verify(fixture.sandbox, never()).uploadFile(eq("/tmp/report.xlsx"), any(Path.class));
    }

    @Test
    void stagesAttachmentIntoTheWorkspaceAndRecordsItsReference() {
        var fixture = fixture();
        service.ensureSandboxReady("session-1");
        var bytes = "photo".getBytes(StandardCharsets.UTF_8);
        when(fixture.storage.headObject("uploads", "ai/uploads/photo.jpg"))
                .thenReturn(new ObjectStorageService.ObjectMetadata(5L, "etag-photo", "image/jpeg", "now"));
        when(fixture.storage.downloadObject("uploads", "ai/uploads/photo.jpg")).thenReturn(bytes);

        var staged = service.stageAttachments("session-1", "user-1", List.of(new PendingFile(
                "IMG_0001.JPG", "uploads", "ai/uploads/photo.jpg", "image/jpeg")));

        assertEquals(Map.of("ai/uploads/photo.jpg", "/workspace/attachments/session-1/IMG_0001.JPG"), staged);
        assertArrayEquals(bytes, fixture.uploads.get("/workspace/attachments/session-1/IMG_0001.JPG"));
        var captor = ArgumentCaptor.forClass(SessionAttachmentRef.class);
        verify(fixture.repository).insert(captor.capture());
        var reference = captor.getValue();
        assertEquals("session-1", reference.sessionId);
        assertEquals(SessionAttachmentRef.KIND_SANDBOX, reference.kind);
        assertEquals("/workspace/attachments/session-1/IMG_0001.JPG", reference.targetPath);
        assertEquals("IMG_0001.JPG", reference.fileName);
        assertEquals("uploads", reference.container);
        assertEquals("ai/uploads/photo.jpg", reference.blobName);
        assertEquals("image/jpeg", reference.contentType);
    }

    @Test
    void recordsAttachmentWithoutMaterializingTheSandbox() {
        var fixture = fixture();
        when(fixture.storage.headObject("uploads", "ai/uploads/photo.jpg"))
                .thenReturn(new ObjectStorageService.ObjectMetadata(5L, "etag-photo", "image/jpeg", "now"));

        var staged = service.stageAttachments("session-1", "user-1", List.of(new PendingFile(
                "photo.jpg", "uploads", "ai/uploads/photo.jpg", "image/jpeg")));

        assertEquals(Map.of("ai/uploads/photo.jpg", "/workspace/attachments/session-1/photo.jpg"), staged);
        verify(fixture.provider, never()).acquire(any(), any(), any());
        verify(fixture.sandbox, never()).uploadFile(any(), any(Path.class));
        var captor = ArgumentCaptor.forClass(SessionAttachmentRef.class);
        verify(fixture.repository).insert(captor.capture());
        assertEquals("/workspace/attachments/session-1/photo.jpg", captor.getValue().targetPath);
    }

    @Test
    void readOnlyWorkspaceFallsBackToTheTmpAttachmentsDirectory() {
        var fixture = fixture();
        when(fixture.provider.workspaceWritable()).thenReturn(Boolean.FALSE);
        service.ensureSandboxReady("session-1");
        var bytes = "photo".getBytes(StandardCharsets.UTF_8);
        when(fixture.storage.headObject("uploads", "ai/uploads/photo.jpg"))
                .thenReturn(new ObjectStorageService.ObjectMetadata(5L, "etag-photo", "image/jpeg", "now"));
        when(fixture.storage.downloadObject("uploads", "ai/uploads/photo.jpg")).thenReturn(bytes);

        var staged = service.stageAttachments("session-1", "user-1", List.of(new PendingFile(
                "photo.jpg", "uploads", "ai/uploads/photo.jpg", "image/jpeg")));

        assertEquals(Map.of("ai/uploads/photo.jpg", "/tmp/attachments/photo.jpg"), staged);
        assertArrayEquals(bytes, fixture.uploads.get("/tmp/attachments/photo.jpg"));
    }

    @Test
    void skipsAttachmentOverTheSizeLimit() {
        var fixture = fixture();
        service.ensureSandboxReady("session-1");
        service.attachmentMaxBytes = 1024L;
        when(fixture.storage.headObject("uploads", "ai/uploads/huge.mp4"))
                .thenReturn(new ObjectStorageService.ObjectMetadata(4096L, "etag-huge", "video/mp4", "now"));

        var staged = service.stageAttachments("session-1", "user-1", List.of(new PendingFile(
                "huge.mp4", "uploads", "ai/uploads/huge.mp4", "video/mp4")));

        assertEquals(Map.of(), staged);
        verify(fixture.storage, never()).downloadObjectToFile(any(), any(), any());
        verify(fixture.repository, never()).insert(any());
    }

    @Test
    void stagesEachBlobOnlyOnce() {
        var fixture = fixture();
        var existing = reference("staged", "photo.jpg", "/workspace/attachments/session-1/photo.jpg", "ai/uploads/photo.jpg", 1);
        existing.container = "uploads";
        when(fixture.repository.findSandboxAttachments("session-1", "user-1")).thenReturn(List.of(existing));

        var staged = service.stageAttachments("session-1", "user-1", List.of(new PendingFile(
                "photo.jpg", "uploads", "ai/uploads/photo.jpg", "image/jpeg")));

        assertEquals(Map.of("ai/uploads/photo.jpg", "/workspace/attachments/session-1/photo.jpg"), staged);
        verify(fixture.storage, never()).headObject(any(), any());
        verify(fixture.repository, never()).insert(any());
    }

    @Test
    void stagesAPictureOfACloudConversation() {
        var fixture = fixture();
        service.ensureSandboxReady("session-1");
        var bytes = "photo".getBytes(StandardCharsets.UTF_8);
        when(fixture.storage.headObject("uploads", "ai/conv/session-1/photo.jpg"))
                .thenReturn(new ObjectStorageService.ObjectMetadata(5L, "etag-photo", "image/jpeg", "now"));
        when(fixture.storage.downloadObject("uploads", "ai/conv/session-1/photo.jpg")).thenReturn(bytes);

        var staged = service.stageAttachments("session-1", "user-1", List.of(new PendingFile(
                "photo.jpg", "uploads", "ai/conv/session-1/photo.jpg", "image/jpeg")));

        assertEquals(Map.of("ai/conv/session-1/photo.jpg", "/workspace/attachments/session-1/photo.jpg"), staged);
        assertArrayEquals(bytes, fixture.uploads.get("/workspace/attachments/session-1/photo.jpg"));
    }

    @Test
    void restoresAPictureOfACloudConversation() {
        var fixture = fixture();
        var reference = reference("staged", "photo.jpg", "/workspace/attachments/session-1/photo.jpg", "ai/conv/session-1/photo.jpg", 1);
        reference.container = "uploads";
        when(fixture.repository.findSandboxAttachments("session-1", "user-1")).thenReturn(List.of(reference));
        when(fixture.storage.headObject("uploads", "ai/conv/session-1/photo.jpg"))
                .thenReturn(new ObjectStorageService.ObjectMetadata(3L, "etag-staged", "image/jpeg", "now"));
        when(fixture.storage.downloadObject("uploads", "ai/conv/session-1/photo.jpg")).thenReturn("img".getBytes(StandardCharsets.UTF_8));

        service.ensureSandboxReady("session-1");

        assertEquals("img", new String(fixture.uploads.get("/workspace/attachments/session-1/photo.jpg"), StandardCharsets.UTF_8));
    }

    @Test
    void restoresAPictureThatAForkBroughtFromItsSource() {
        var fixture = fixture();
        var reference = reference("staged", "photo.jpg", "/workspace/attachments/session-0/photo.jpg", "ai/conv/session-0/photo.jpg", 1);
        reference.container = "uploads";
        when(fixture.repository.findSandboxAttachments("session-1", "user-1")).thenReturn(List.of(reference));
        when(fixture.storage.headObject("uploads", "ai/conv/session-0/photo.jpg"))
                .thenReturn(new ObjectStorageService.ObjectMetadata(3L, "etag-staged", "image/jpeg", "now"));
        when(fixture.storage.downloadObject("uploads", "ai/conv/session-0/photo.jpg")).thenReturn("img".getBytes(StandardCharsets.UTF_8));

        service.ensureSandboxReady("session-1");

        assertEquals("img", new String(fixture.uploads.get("/workspace/attachments/session-0/photo.jpg"), StandardCharsets.UTF_8));
    }

    @Test
    void skipsAPictureOfAnotherConversation() {
        var fixture = fixture();

        var staged = service.stageAttachments("session-1", "user-1", List.of(new PendingFile(
                "photo.jpg", "uploads", "ai/conv/session-2/photo.jpg", "image/jpeg")));

        assertEquals(Map.of(), staged);
        verify(fixture.storage, never()).headObject(any(), any());
        verify(fixture.repository, never()).insert(any());
    }

    @Test
    void skipsSourcesOutsideThePlatformStorage() {
        var fixture = fixture();

        var staged = service.stageAttachments("session-1", "user-1", List.of(new PendingFile(
                "photo.jpg", "artifacts", "ai/uploads/photo.jpg", "image/jpeg")));

        assertEquals(Map.of(), staged);
        verify(fixture.storage, never()).headObject(any(), any());
        verify(fixture.repository, never()).insert(any());
        verify(fixture.sandbox, never()).uploadFile(any(), any(Path.class));
    }

    @Test
    void attachmentLimitPrefersTheLiveSystemSettingOverTheDeploymentDefault() {
        fixture();
        service.attachmentMaxBytes = 1024L;
        service.attachmentMaxBytesSupplier = () -> 4096L;
        assertEquals(4096L, service.sandboxFileService.attachmentLimit());

        service.attachmentMaxBytesSupplier = () -> 0L;
        assertEquals(1024L, service.sandboxFileService.attachmentLimit());
    }

    @Test
    void restoresStagedAttachmentFromItsRecordedPath() {
        var fixture = fixture();
        var reference = reference("staged", "photo.jpg", "/workspace/attachments/session-1/photo.jpg", "ai/uploads/photo.jpg", 1);
        reference.container = "uploads";
        when(fixture.repository.findSandboxAttachments("session-1", "user-1")).thenReturn(List.of(reference));
        var bytes = "img".getBytes(StandardCharsets.UTF_8);
        when(fixture.storage.headObject("uploads", "ai/uploads/photo.jpg"))
                .thenReturn(new ObjectStorageService.ObjectMetadata((long) bytes.length, "etag-staged", "image/jpeg", "now"));
        when(fixture.storage.downloadObject("uploads", "ai/uploads/photo.jpg")).thenReturn(bytes);

        service.ensureSandboxReady("session-1");

        assertEquals("img", new String(fixture.uploads.get("/workspace/attachments/session-1/photo.jpg"), StandardCharsets.UTF_8));
    }

    private Fixture fixture() {
        return fixture(null);
    }

    private Fixture fixture(SandboxSnapshotService snapshotService) {
        var provider = mock(SandboxProvider.class);
        var sandbox = mock(Sandbox.class);
        when(sandbox.getId()).thenReturn("sandbox-1");
        when(sandbox.getStatus()).thenReturn(SandboxStatus.READY);
        when(provider.workspaceWritable()).thenReturn(Boolean.TRUE);
        when(provider.acquire(any(), eq("session-1"), eq("user-1"))).thenReturn(sandbox);
        var storage = mock(ObjectStorageService.class);
        var resolver = mock(ObjectStorageServiceResolver.class);
        when(resolver.resolve()).thenReturn(storage);
        when(resolver.sandboxContainer()).thenReturn("sandbox");
        when(resolver.multimodalContainer()).thenReturn("uploads");
        // the production path downloads to a temp file and streams it to the sandbox; keep the old
        // downloadObject stubs meaningful by serving the same bytes through both entry points
        doAnswer(invocation -> {
            var container = invocation.getArgument(0, String.class);
            var blobName = invocation.getArgument(1, String.class);
            var content = storage.downloadObject(container, blobName);
            if (content != null) {
                Path target = invocation.getArgument(2);
                Files.write(target, content);
            }
            return null;
        }).when(storage).downloadObjectToFile(any(), any(), any());
        var uploads = new LinkedHashMap<String, byte[]>();
        doAnswer(invocation -> {
            var path = invocation.getArgument(0, String.class);
            Path file = invocation.getArgument(1);
            uploads.put(path, Files.readAllBytes(file));
            return null;
        }).when(sandbox).uploadFile(any(), any(Path.class));
        var repository = mock(SessionAttachmentRefRepository.class);
        when(repository.findSandboxAttachments("session-1", "user-1")).thenReturn(List.of());
        var config = new SandboxConfig();
        config.enabled = Boolean.TRUE;
        service = new SandboxService(provider, config, null,
                new SandboxServiceDependencies(snapshotService, resolver, null, repository));
        service.createSessionSandbox(config, "session-1", "user-1", null);
        return new Fixture(provider, sandbox, storage, repository, uploads);
    }

    private SessionAttachmentRef reference(String id, String fileName, String targetPath, String blobName, int age) {
        var reference = new SessionAttachmentRef();
        reference.id = id;
        reference.sessionId = "session-1";
        reference.userId = "user-1";
        reference.kind = SessionAttachmentRef.KIND_SANDBOX;
        reference.fileName = fileName;
        reference.targetPath = targetPath;
        reference.container = "sandbox";
        reference.blobName = blobName;
        reference.sourceETag = "etag-" + id;
        reference.sourceSizeBytes = 3L;
        reference.createdAt = ZonedDateTime.now().minusMinutes(age);
        return reference;
    }

    private record Fixture(SandboxProvider provider, Sandbox sandbox, ObjectStorageService storage,
                           SessionAttachmentRefRepository repository, Map<String, byte[]> uploads) {
    }
}
