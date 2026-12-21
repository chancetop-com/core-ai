package ai.core.server.file;

import ai.core.server.blob.ObjectStorageService;
import ai.core.server.blob.ObjectStorageServiceResolver;
import ai.core.server.domain.FileRecord;
import core.framework.util.Encodings;
import core.framework.web.exception.ForbiddenException;
import core.framework.web.exception.NotFoundException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.ZonedDateTime;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class FileServiceTest {
    private static final Random NOISE = new Random(42);
    private FileService service;
    private ObjectStorageService storage;
    private ObjectStorageServiceResolver resolver;
    private FileRecordStore fileRecordStore;

    @BeforeEach
    void setUp() {
        service = new FileService();
        fileRecordStore = mock(FileRecordStore.class);
        service.fileRecordStore = fileRecordStore;
        storage = mock(ObjectStorageService.class);
        resolver = mock(ObjectStorageServiceResolver.class);
        service.storageResolver = resolver;
        when(resolver.resolve()).thenReturn(storage);
    }

    @Test
    void shareCreatesToken() {
        var record = file("file-1");
        when(fileRecordStore.get("file-1")).thenReturn(Optional.of(record));
        when(fileRecordStore.claimShareToken(eq("file-1"), eq("user-1"), any(), any())).thenReturn(Boolean.TRUE);

        var shared = service.share("file-1", "user-1");

        assertSame(record, shared);
        assertNotNull(shared.shareToken);
        assertNotNull(shared.sharedAt);
        verify(fileRecordStore).claimShareToken(eq("file-1"), eq("user-1"), eq(shared.shareToken), eq(shared.sharedAt));
    }

    @Test
    void shareReusesExistingToken() {
        var record = file("file-1");
        record.shareToken = "existing-token";
        record.sharedAt = ZonedDateTime.now();
        when(fileRecordStore.get("file-1")).thenReturn(Optional.of(record));

        var shared = service.share("file-1", "user-1");

        assertEquals("existing-token", shared.shareToken);
        verify(fileRecordStore, never()).claimShareToken(any(), any(), any(), any());
    }

    @Test
    void shareReturnsTokenCreatedByConcurrentRequest() {
        var record = file("file-1");
        var latest = file("file-1");
        latest.shareToken = "concurrent-token";
        latest.sharedAt = ZonedDateTime.now();
        when(fileRecordStore.get("file-1")).thenReturn(Optional.of(record)).thenReturn(Optional.of(latest));
        when(fileRecordStore.claimShareToken(eq("file-1"), eq("user-1"), any(), any())).thenReturn(Boolean.FALSE);

        var shared = service.share("file-1", "user-1");

        assertEquals("concurrent-token", shared.shareToken);
    }

    @Test
    void shareRejectsNonOwner() {
        var record = file("file-1");
        record.userId = "user-2";
        when(fileRecordStore.get("file-1")).thenReturn(Optional.of(record));

        assertThrows(ForbiddenException.class, () -> service.share("file-1", "user-1"));
        verify(fileRecordStore, never()).claimShareToken(any(), any(), any(), any());
    }

    @Test
    void getSharedFindsByToken() {
        var record = file("file-1");
        when(fileRecordStore.find(any(FileRecordQuery.class))).thenReturn(List.of(record));

        assertSame(record, service.getShared("token"));
    }

    @Test
    void getSharedThrowsForMissingToken() {
        when(fileRecordStore.find(any(FileRecordQuery.class))).thenReturn(List.of());

        assertThrows(NotFoundException.class, () -> service.getShared("missing"));
    }

    @Test
    void uploadStoresContentInObjectStorageWhenConfigured() throws IOException {
        when(resolver.artifactContainer()).thenReturn("artifacts");
        var tempFile = tempFile("hello video".getBytes(StandardCharsets.UTF_8));

        var record = service.upload("user-1", "v.mp4", "video/mp4", tempFile);

        assertNull(record.data);
        assertEquals("artifacts/artifacts/" + record.id + ".mp4", record.storagePath);
        assertEquals(11L, record.size);
        verify(storage).uploadObject(eq("artifacts"), eq("artifacts/" + record.id + ".mp4"), any(Path.class), eq("video/mp4"));
        verify(fileRecordStore).insert(record);
    }

    @Test
    void uploadStoresBase64WhenObjectStorageNotConfigured() throws IOException {
        when(resolver.resolve()).thenReturn(null);
        var payload = "legacy content".getBytes(StandardCharsets.UTF_8);
        var tempFile = tempFile(payload);

        var record = service.upload("user-1", "doc.txt", "text/plain", tempFile);

        assertNull(record.storagePath);
        assertArrayEquals(payload, Base64.getDecoder().decode(record.data));
        assertEquals((long) payload.length, record.size);
    }

    @Test
    void uploadStoresThumbnailForImage() throws IOException {
        when(resolver.artifactContainer()).thenReturn("artifacts");
        var tempFile = tempFile(png(1000, 600));

        var record = service.upload("user-1", "generated.png", "image/png", tempFile);

        assertEquals("artifacts/artifacts/" + record.id + ".thumb.jpg", record.thumbStoragePath);
        verify(storage).uploadObject(eq("artifacts"), eq("artifacts/" + record.id + ".thumb.jpg"), any(Path.class), eq("image/jpeg"));
    }

    @Test
    void uploadPublicArtifactLandsInThePublicContainer() throws IOException {
        when(resolver.artifactContainer()).thenReturn("artifacts");
        when(resolver.publicArtifactContainer()).thenReturn("public-artifacts");
        var tempFile = tempFile("<h1>page</h1>".getBytes(StandardCharsets.UTF_8));

        var record = service.upload("user-1", "page.html", "text/html", tempFile, true);

        assertEquals("public-artifacts/artifacts/" + record.id + ".html", record.storagePath);
        verify(storage).uploadObject(eq("public-artifacts"), eq("artifacts/" + record.id + ".html"), any(Path.class), eq("text/html"));
    }

    @Test
    void uploadPublicArtifactFallsBackToThePrivateContainerWhenThePublicUploadFails() throws IOException {
        when(resolver.artifactContainer()).thenReturn("artifacts");
        when(resolver.publicArtifactContainer()).thenReturn("public-artifacts");
        doThrow(new IllegalStateException("container not found")).when(storage)
                .uploadObject(eq("public-artifacts"), any(), any(Path.class), any());
        var tempFile = tempFile("<h1>page</h1>".getBytes(StandardCharsets.UTF_8));

        var record = service.upload("user-1", "page.html", "text/html", tempFile, true);

        assertEquals("artifacts/artifacts/" + record.id + ".html", record.storagePath);
        verify(storage).uploadObject(eq("artifacts"), eq("artifacts/" + record.id + ".html"), any(Path.class), eq("text/html"));
    }

    @Test
    void publicUrlReturnsDirectObjectStorageUrlForPublicArtifact() {
        when(resolver.publicArtifactContainer()).thenReturn("public-artifacts");
        var record = file("file-1");
        record.storagePath = "public-artifacts/artifacts/file-1.html";
        when(storage.publicUrl("public-artifacts", "artifacts/file-1.html"))
                .thenReturn("https://blob.example.com/public-artifacts/artifacts/file-1.html");

        assertEquals("https://blob.example.com/public-artifacts/artifacts/file-1.html", service.publicUrl(record));
    }

    @Test
    void publicUrlIsNullForPrivateArtifact() {
        when(resolver.publicArtifactContainer()).thenReturn("public-artifacts");
        var record = file("file-1");
        record.storagePath = "artifacts/artifacts/file-1.html";

        assertNull(service.publicUrl(record));
        verify(storage, never()).publicUrl(any(), any());
    }

    @Test
    void uploadIfAbsentPublicDoesNotReusePrivateRecord() throws IOException {
        when(resolver.artifactContainer()).thenReturn("artifacts");
        when(resolver.publicArtifactContainer()).thenReturn("public-artifacts");
        var existing = file("file-1");
        existing.storagePath = "artifacts/artifacts/file-1.html";
        when(fileRecordStore.find(any(FileRecordQuery.class))).thenReturn(List.of(existing));
        var tempFile = tempFile("same content".getBytes(StandardCharsets.UTF_8));

        var record = service.uploadIfAbsent("user-1", "page.html", "text/html", tempFile, true);

        assertNotSame(existing, record);
        assertTrue(record.storagePath.startsWith("public-artifacts/"));
        verify(fileRecordStore).insert(record);
    }

    @Test
    void uploadIfAbsentPublicReusesRecordAlreadyInThePublicContainer() throws IOException {
        when(resolver.publicArtifactContainer()).thenReturn("public-artifacts");
        var existing = file("file-1");
        existing.storagePath = "public-artifacts/artifacts/file-1.html";
        when(fileRecordStore.find(any(FileRecordQuery.class))).thenReturn(List.of(existing));
        var tempFile = tempFile("same content".getBytes(StandardCharsets.UTF_8));

        var record = service.uploadIfAbsent("user-1", "page.html", "text/html", tempFile, true);

        assertSame(existing, record);
        verify(fileRecordStore, never()).insert(any(FileRecord.class));
    }

    @Test
    void getBytesReadsFromObjectStorageWhenMigrated() {
        var record = file("file-1");
        record.storagePath = "uploads/artifacts/file-1.pdf";
        when(storage.downloadObject("uploads", "artifacts/file-1.pdf")).thenReturn(new byte[]{1, 2, 3});

        var bytes = service.getBytes(record);

        assertArrayEquals(new byte[]{1, 2, 3}, bytes);
    }

    @Test
    void getBytesDecodesLegacyBase64() {
        var record = file("file-1");
        record.data = Base64.getEncoder().encodeToString(new byte[]{4, 5, 6});

        var bytes = service.getBytes(record);

        assertArrayEquals(new byte[]{4, 5, 6}, bytes);
    }

    @Test
    void downloadUrlResolvesPresignedUrlForMigratedContent() {
        var record = file("file-1");
        record.storagePath = "uploads/artifacts/file-1.mp4";
        when(storage.generateDownloadCredential("uploads", "artifacts/file-1.mp4"))
                .thenReturn(new ObjectStorageService.DownloadCredential("https://presigned/url", "uploads", "artifacts/file-1.mp4", "exp"));

        var url = service.downloadUrl(record);

        assertEquals("https://presigned/url", url);
    }

    @Test
    void downloadUrlReturnsNullForLegacyContent() {
        assertNull(service.downloadUrl(file("file-1")));
    }

    @Test
    void downloadCredentialReturnsFullCredentialForMigratedContent() {
        var record = file("file-1");
        record.storagePath = "uploads/artifacts/file-1.mp4";
        when(storage.generateDownloadCredential("uploads", "artifacts/file-1.mp4"))
                .thenReturn(new ObjectStorageService.DownloadCredential("https://presigned/url", "uploads", "artifacts/file-1.mp4", "exp"));

        var credential = service.downloadCredential(record);

        assertEquals("https://presigned/url", credential.downloadUrl());
        assertEquals("exp", credential.expiresAt());
    }

    @Test
    void downloadCredentialReturnsNullForLegacyContent() {
        assertNull(service.downloadCredential(file("file-1")));
    }

    @Test
    void thumbnailReturnsStoredObject() {
        var record = file("file-1");
        record.thumbStoragePath = "artifacts/artifacts/file-1.thumb.jpg";
        when(storage.downloadObject("artifacts", "artifacts/file-1.thumb.jpg")).thenReturn(new byte[]{1, 2, 3});

        assertArrayEquals(new byte[]{1, 2, 3}, service.thumbnail(record));
    }

    @Test
    void thumbnailGeneratesAndPersistsForLegacyImage() throws IOException {
        var record = file("file-1");
        record.contentType = "image/png";
        record.storagePath = "artifacts/artifacts/file-1.png";
        record.size = 1024L;
        when(storage.downloadObject("artifacts", "artifacts/file-1.png")).thenReturn(png(1000, 600));
        when(resolver.artifactContainer()).thenReturn("artifacts");

        var thumbnail = service.thumbnail(record);

        assertNotNull(thumbnail);
        assertEquals("artifacts/artifacts/file-1.thumb.jpg", record.thumbStoragePath);
        verify(storage).uploadObject(eq("artifacts"), eq("artifacts/file-1.thumb.jpg"), any(Path.class), eq("image/jpeg"));
        verify(fileRecordStore).updateThumbStoragePath("file-1", "artifacts/artifacts/file-1.thumb.jpg");
    }

    @Test
    void thumbnailSkipsUnsupportedContentType() {
        var record = file("file-1");
        record.contentType = "video/mp4";

        assertNull(service.thumbnail(record));
        verify(storage, never()).downloadObject(any(), any());
    }

    @Test
    void thumbnailSkipsWhenObjectStorageNotConfigured() {
        when(resolver.resolve()).thenReturn(null);
        var record = file("file-1");
        record.contentType = "image/png";

        assertNull(service.thumbnail(record));
    }

    @Test
    void thumbnailKeepsOriginalWhenSourceIsUndecodable() {
        var record = file("file-1");
        record.contentType = "image/png";
        record.storagePath = "artifacts/artifacts/file-1.png";
        record.size = 1024L;
        when(storage.downloadObject("artifacts", "artifacts/file-1.png")).thenReturn(new byte[200 * 1024]);

        assertNull(service.thumbnail(record));
        verify(fileRecordStore, never()).updateThumbStoragePath(any(), any());
    }

    @Test
    void deleteRemovesObjectWhenMigrated() {
        var record = file("file-1");
        record.storagePath = "uploads/artifacts/file-1.zip";
        record.thumbStoragePath = "uploads/artifacts/file-1.thumb.jpg";
        when(fileRecordStore.get("file-1")).thenReturn(Optional.of(record));

        service.delete("file-1");

        verify(storage).deleteObject("uploads", "artifacts/file-1.zip");
        verify(storage).deleteObject("uploads", "artifacts/file-1.thumb.jpg");
        verify(fileRecordStore).delete("file-1");
    }

    @Test
    void uploadStoresContentHash() throws IOException, NoSuchAlgorithmException {
        when(resolver.artifactContainer()).thenReturn("artifacts");
        var payload = "hello video".getBytes(StandardCharsets.UTF_8);
        var tempFile = tempFile(payload);

        var record = service.upload("user-1", "v.mp4", "video/mp4", tempFile);

        assertEquals(md5(payload), record.contentHash);
    }

    @Test
    void uploadIfAbsentReusesExistingRecordWhenContentMatches() throws IOException {
        var existing = file("file-1");
        when(fileRecordStore.find(any(FileRecordQuery.class))).thenReturn(List.of(existing));
        var tempFile = tempFile("same content".getBytes(StandardCharsets.UTF_8));

        var record = service.uploadIfAbsent("user-1", "v.mp4", "video/mp4", tempFile);

        assertSame(existing, record);
        verify(fileRecordStore, never()).insert(any(FileRecord.class));
        assertFalse(Files.exists(tempFile));
    }

    @Test
    void uploadIfAbsentUploadsWhenNoContentMatch() throws IOException {
        when(fileRecordStore.find(any(FileRecordQuery.class))).thenReturn(List.of());
        when(resolver.artifactContainer()).thenReturn("artifacts");
        var tempFile = tempFile("new content".getBytes(StandardCharsets.UTF_8));

        var record = service.uploadIfAbsent("user-1", "v.mp4", "video/mp4", tempFile);

        assertNotNull(record.id);
        verify(fileRecordStore).insert(record);
    }

    @Test
    void findByContentHashReturnsOldestRecordWhenDuplicatesExist() {
        var oldest = file("file-1");
        var duplicate = file("file-2");
        when(fileRecordStore.find(any(FileRecordQuery.class))).thenReturn(List.of(oldest, duplicate));

        var found = service.findByContentHash("user-1", "3eb9aacdd2227af48c8948c2c5d9f2fd");

        assertSame(oldest, found.orElseThrow());
        var query = ArgumentCaptor.forClass(FileRecordQuery.class);
        verify(fileRecordStore).find(query.capture());
        assertEquals(1, query.getValue().limit);
        assertTrue(query.getValue().ascending);
    }

    @Test
    void resolveUsesRecordIdForNonShortReferences() {
        var record = file("file-1");
        when(fileRecordStore.get("file-1")).thenReturn(Optional.of(record));

        assertSame(record, service.resolve("file-1"));
        verify(fileRecordStore, never()).getByShortId(any());
    }

    @Test
    void resolveFindsRecordByShortId() {
        var record = file("file-1");
        record.shortId = "f_abc1234567";
        when(fileRecordStore.getByShortId("f_abc1234567")).thenReturn(Optional.of(record));

        assertSame(record, service.resolve("f_abc1234567"));
        verify(fileRecordStore, never()).get(any());
    }

    @Test
    void resolveKeepsTheGivenReferenceInNotFoundMessage() {
        when(fileRecordStore.getByShortId("f_missing000")).thenReturn(Optional.empty());

        var error = assertThrows(NotFoundException.class, () -> service.resolve("f_missing000"));
        assertEquals("file not found, id=f_missing000", error.getMessage());
    }

    @Test
    void getOwnedResolvesShortReferenceAndRejectsNonOwner() {
        var record = file("file-1");
        record.userId = "user-2";
        record.shortId = "f_abc1234567";
        when(fileRecordStore.getByShortId("f_abc1234567")).thenReturn(Optional.of(record));

        assertThrows(ForbiddenException.class, () -> service.getOwned("f_abc1234567", "user-1"));
    }

    @Test
    void ensureShortIdReusesAssignedValue() {
        var record = file("file-1");
        record.shortId = "f_abc1234567";

        assertEquals("f_abc1234567", service.ensureShortId(record));
        verify(fileRecordStore, never()).claimShortId(any(), any());
    }

    @Test
    void ensureShortIdClaimsACandidateOnFirstUse() {
        var record = file("file-1");
        when(fileRecordStore.claimShortId(eq("file-1"), any())).thenReturn(Boolean.TRUE);

        var shortId = service.ensureShortId(record);

        assertTrue(shortId.startsWith("f_"));
        assertEquals(shortId, record.shortId);
        verify(fileRecordStore).claimShortId("file-1", shortId);
    }

    @Test
    void ensureShortIdReturnsValueAssignedByConcurrentCaller() {
        var record = file("file-1");
        var latest = file("file-1");
        latest.shortId = "f_concur00000";
        when(fileRecordStore.claimShortId(eq("file-1"), any())).thenReturn(Boolean.FALSE);
        when(fileRecordStore.get("file-1")).thenReturn(Optional.of(latest));

        assertEquals("f_concur00000", service.ensureShortId(record));
        assertEquals("f_concur00000", record.shortId);
    }

    @Test
    void ensureShortIdRedrawsWhenCandidateCollides() {
        var record = file("file-1");
        when(fileRecordStore.claimShortId(eq("file-1"), any()))
                .thenThrow(new IllegalArgumentException("duplicate key value violates unique constraint"))
                .thenReturn(Boolean.TRUE);

        var shortId = service.ensureShortId(record);

        assertTrue(shortId.startsWith("f_"));
        verify(fileRecordStore, times(2)).claimShortId(eq("file-1"), any());
    }

    private Path tempFile(byte[] content) throws IOException {
        var path = Files.createTempFile("file-service-test", ".tmp");
        Files.write(path, content);
        return path;
    }

    private byte[] png(int width, int height) throws IOException {
        var image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        for (var y = 0; y < height; y++) {
            for (var x = 0; x < width; x++) {
                image.setRGB(x, y, NOISE.nextInt(0xFFFFFF));
            }
        }
        var output = new ByteArrayOutputStream();
        ImageIO.write(image, "png", output);
        return output.toByteArray();
    }

    private String md5(byte[] payload) throws NoSuchAlgorithmException {
        return Encodings.hex(MessageDigest.getInstance("MD5").digest(payload));
    }

    private FileRecord file(String id) {
        var record = new FileRecord();
        record.id = id;
        record.userId = "user-1";
        record.fileName = "report.html";
        record.size = 128L;
        record.createdAt = ZonedDateTime.now();
        return record;
    }
}
