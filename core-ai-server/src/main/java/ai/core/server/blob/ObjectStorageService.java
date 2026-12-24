package ai.core.server.blob;

import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Provider-agnostic object storage abstraction for generating pre-signed upload credentials
 * and downloading stored objects.
 * <p>
 * Implementations handle provider-specific credential generation (SAS for Azure,
 * pre-signed URL for S3/MinIO, etc.). Switch providers by implementing this interface
 * and updating the binding in {@code ObjectStorageModule}.
 *
 * @author stephen
 */
public interface ObjectStorageService {

    UploadCredential generateUploadCredential(String container, String blobName);

    /** Pre-signed read URL for direct browser downloads; the storage backend handles Range/ETag natively. */
    DownloadCredential generateDownloadCredential(String container, String blobName);

    /**
     * Direct URL for an object in a public-read container, carrying no signature and never expiring.
     * Null when the deployment has no public base URL configured; such objects stay reachable through
     * {@link #generateDownloadCredential}.
     */
    default String publicUrl(String container, String blobName) {
        return null;
    }

    byte[] downloadObject(String container, String blobName);

    /** Server-side streaming upload from a local file (snapshot capture path). */
    void uploadObject(String container, String blobName, Path file);

    /** Upload with an explicit content type so direct downloads carry the right Content-Type header. */
    default void uploadObject(String container, String blobName, Path file, String contentType) {
        uploadObject(container, blobName, file);
    }

    /** Server-side upload from an in-memory buffer, for bytes that are already materialized (skill resources, thumbnails). */
    void uploadObject(String container, String blobName, byte[] data, String contentType);

    /** Server-side streaming download to a local file (snapshot restore path). */
    void downloadObjectToFile(String container, String blobName, Path target);

    ObjectMetadata headObject(String container, String blobName);

    /** Whether the object exists; 404 (missing) returns false, other errors throw. */
    boolean exists(String container, String blobName);

    /** Delete an object; missing objects (404) are treated as success. */
    void deleteObject(String container, String blobName);

    default void copyObject(String sourceContainer, String sourceBlobName, String targetContainer, String targetBlobName) {
        Path temp = null;
        try {
            temp = Files.createTempFile("object-copy-", ".bin");
            var contentType = resolveCopyContentType(sourceContainer, sourceBlobName);
            downloadObjectToFile(sourceContainer, sourceBlobName, temp);
            uploadObject(targetContainer, targetBlobName, temp, contentType);
        } catch (IOException e) {
            throw new RuntimeException("failed to copy object: " + sourceContainer + "/" + sourceBlobName + " -> " + targetContainer + "/" + targetBlobName, e);
        } finally {
            deleteTempQuietly(temp);
        }
    }

    private String resolveCopyContentType(String container, String blobName) {
        try {
            var metadata = headObject(container, blobName);
            return metadata != null ? metadata.contentType() : null;
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    private void deleteTempQuietly(Path temp) {
        if (temp == null) return;
        try {
            Files.deleteIfExists(temp);
        } catch (IOException e) {
            LoggerFactory.getLogger(ObjectStorageService.class).debug("failed to delete temp copy file: {}", temp, e);
        }
    }

    record ObjectMetadata(Long sizeBytes, String etag, String contentType, String lastModified) {
    }

    record UploadCredential(String uploadUrl, String blobUrl, String container, String blobName, String expiresAt) {
    }

    record DownloadCredential(String downloadUrl, String container, String blobName, String expiresAt) {
    }
}
