package ai.core.server.blob;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Locale;

/**
 * Azure Blob Storage implementation of {@link ObjectStorageService}.
 * Delegates SAS token generation to {@link AzureBlobSasService}.
 *
 * @author stephen
 */
public class AzureObjectStorageService implements ObjectStorageService {
    private static final Logger LOGGER = LoggerFactory.getLogger(AzureObjectStorageService.class);
    private static final Duration TRANSFER_TIMEOUT = Duration.ofMinutes(10);
    private static final long DEFAULT_SINGLE_PUT_THRESHOLD_BYTES = 64L * 1024 * 1024;
    private static final int DEFAULT_BLOCK_SIZE_BYTES = 8 * 1024 * 1024;

    private static String encodeBlockId(int index) {
        return Base64.getEncoder().encodeToString(String.format(Locale.ROOT, "%09d", index).getBytes(StandardCharsets.UTF_8));
    }

    private static String appendQuery(String url, String query) {
        return url + (url.contains("?") ? "&" : "?") + query;
    }

    private static String describeException(Throwable error) {
        var message = error.getMessage();
        if (message != null && !message.isBlank()) {
            return error.getClass().getSimpleName() + ": " + message;
        }
        var cause = error.getCause();
        if (cause != null && cause.getMessage() != null && !cause.getMessage().isBlank()) {
            return error.getClass().getSimpleName() + " (" + cause.getClass().getSimpleName() + ": " + cause.getMessage() + ")";
        }
        return error.getClass().getSimpleName();
    }

    // best-effort cleanup of a partially written download; must not mask the original failure
    private static void deletePartialFileQuietly(Path target) {
        try {
            Files.deleteIfExists(target);
        } catch (IOException e) {
            LOGGER.warn("failed to delete partial download file: {}", target, e);
        }
    }

    private final AzureBlobSasService sasService;
    private final String publicBaseUrl;
    private final String cdnBaseUrl;
    private final long singlePutThresholdBytes;
    private final int blockSizeBytes;
    private final HttpClient httpClient;

    public AzureObjectStorageService(AzureBlobSasService sasService, String publicBaseUrl) {
        this(sasService, publicBaseUrl, null);
    }

    public AzureObjectStorageService(AzureBlobSasService sasService, String publicBaseUrl, String cdnBaseUrl) {
        this(sasService, publicBaseUrl, cdnBaseUrl, DEFAULT_SINGLE_PUT_THRESHOLD_BYTES, DEFAULT_BLOCK_SIZE_BYTES);
    }

    AzureObjectStorageService(AzureBlobSasService sasService, String publicBaseUrl, String cdnBaseUrl,
                              long singlePutThresholdBytes, int blockSizeBytes) {
        this.sasService = sasService;
        this.publicBaseUrl = publicBaseUrl;
        this.cdnBaseUrl = cdnBaseUrl;
        this.singlePutThresholdBytes = singlePutThresholdBytes;
        this.blockSizeBytes = blockSizeBytes;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .build();
    }

    @Override
    public UploadCredential generateUploadCredential(String container, String blobName) {
        var result = sasService.generateContainerSas(container, blobName, 10);
        var blobUrl = cdnBaseUrl != null && !cdnBaseUrl.isBlank()
                ? cdnBaseUrl + "/" + result.blobName()
                : publicBaseUrl != null ? publicBaseUrl + "/" + result.container() + "/" + result.blobName() : result.blobUrl();
        return new UploadCredential(result.uploadUrl(), blobUrl, result.container(), result.blobName(), result.expiresAt());
    }

    @Override
    public DownloadCredential generateDownloadCredential(String container, String blobName) {
        var result = sasService.generateReadBlobSas(container, blobName, 60);
        return new DownloadCredential(result.uploadUrl(), result.container(), result.blobName(), result.expiresAt());
    }

    @Override
    public String publicUrl(String container, String blobName) {
        if (publicBaseUrl == null || publicBaseUrl.isBlank()) return null;
        return publicBaseUrl + "/" + container + "/" + blobName;
    }

    @Override
    public byte[] downloadObject(String container, String blobName) {
        var readSas = sasService.generateReadBlobSas(container, blobName, 5);
        try {
            var request = HttpRequest.newBuilder()
                    .uri(URI.create(readSas.uploadUrl()))
                    .timeout(Duration.ofSeconds(30))
                    .GET()
                    .build();
            var response = httpClient.send(request, HttpResponse.BodyHandlers.ofByteArray());
            if (response.statusCode() != 200) {
                throw new RuntimeException("download failed: status=" + response.statusCode() + ", container=" + container + ", blob=" + blobName);
            }
            LOGGER.info("downloaded blob: container={}, blob={}, size={}", container, blobName, response.body().length);
            return response.body();
        } catch (IOException e) {
            throw new RuntimeException("failed to download blob: container=" + container + ", blob=" + blobName, e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new RuntimeException("interrupted while downloading blob", e);
        }
    }

    @Override
    public void uploadObject(String container, String blobName, Path file) {
        uploadObject(container, blobName, file, null);
    }

    @Override
    public void uploadObject(String container, String blobName, Path file, String contentType) {
        var sas = sasService.generateContainerSas(container, blobName, 30);
        try {
            long size = Files.size(file);
            if (size > singlePutThresholdBytes) {
                uploadFileInBlocks(sas.uploadUrl(), file, size, contentType);
            } else {
                uploadSinglePut(sas.uploadUrl(), HttpRequest.BodyPublishers.ofFile(file), contentType);
            }
            LOGGER.info("uploaded blob: container={}, blob={}, size={}", container, blobName, size);
        } catch (IOException e) {
            throw new RuntimeException("failed to upload blob: container=" + container + ", blob=" + blobName + ", error=" + describeException(e), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new RuntimeException("interrupted while uploading blob", e);
        }
    }

    @Override
    public void uploadObject(String container, String blobName, byte[] data, String contentType) {
        var sas = sasService.generateContainerSas(container, blobName, 30);
        try {
            if (data.length > singlePutThresholdBytes) {
                uploadBytesInBlocks(sas.uploadUrl(), data, contentType);
            } else {
                uploadSinglePut(sas.uploadUrl(), HttpRequest.BodyPublishers.ofByteArray(data), contentType);
            }
            LOGGER.info("uploaded blob: container={}, blob={}, size={}", container, blobName, data.length);
        } catch (IOException e) {
            throw new RuntimeException("failed to upload blob: container=" + container + ", blob=" + blobName + ", error=" + describeException(e), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new RuntimeException("interrupted while uploading blob", e);
        }
    }

    private void uploadSinglePut(String uploadUrl, HttpRequest.BodyPublisher body, String contentType) throws IOException, InterruptedException {
        var builder = HttpRequest.newBuilder()
                .uri(URI.create(uploadUrl))
                .timeout(TRANSFER_TIMEOUT)
                .header("x-ms-blob-type", "BlockBlob")
                .PUT(body);
        if (contentType != null && !contentType.isBlank()) {
            builder.header("x-ms-blob-content-type", contentType);
        }
        var response = httpClient.send(builder.build(), HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() != 201) {
            throw new RuntimeException("upload failed: status=" + response.statusCode() + ", body=" + response.body());
        }
    }

    private void uploadFileInBlocks(String uploadUrl, Path file, long fileSize, String contentType) throws IOException, InterruptedException {
        int expectedBlocks = (int) Math.max(1L, (fileSize + blockSizeBytes - 1) / blockSizeBytes);
        List<String> blockIds = new ArrayList<>(expectedBlocks);
        byte[] buffer = new byte[blockSizeBytes];
        try (InputStream in = Files.newInputStream(file)) {
            int index = 0;
            while (true) {
                int read = in.readNBytes(buffer, 0, buffer.length);
                if (read == 0) break;
                String id = encodeBlockId(index);
                putBlock(uploadUrl, id, buffer, 0, read);
                blockIds.add(id);
                index++;
            }
        }
        putBlockList(uploadUrl, blockIds, contentType);
    }

    private void uploadBytesInBlocks(String uploadUrl, byte[] data, String contentType) throws IOException, InterruptedException {
        int expectedBlocks = Math.max(1, (data.length + blockSizeBytes - 1) / blockSizeBytes);
        List<String> blockIds = new ArrayList<>(expectedBlocks);
        int index = 0;
        for (int offset = 0; offset < data.length; offset += blockSizeBytes) {
            int length = Math.min(blockSizeBytes, data.length - offset);
            String id = encodeBlockId(index);
            putBlock(uploadUrl, id, data, offset, length);
            blockIds.add(id);
            index++;
        }
        putBlockList(uploadUrl, blockIds, contentType);
    }

    private void putBlock(String uploadUrl, String blockId, byte[] data, int offset, int length) throws IOException, InterruptedException {
        String encodedId = URLEncoder.encode(blockId, StandardCharsets.UTF_8);
        var request = HttpRequest.newBuilder()
                .uri(URI.create(appendQuery(uploadUrl, "comp=block&blockid=" + encodedId)))
                .timeout(TRANSFER_TIMEOUT)
                .PUT(HttpRequest.BodyPublishers.ofByteArray(data, offset, length))
                .build();
        var response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() != 201) {
            throw new RuntimeException("upload block failed: blockId=" + blockId + ", status=" + response.statusCode() + ", body=" + response.body());
        }
    }

    private void putBlockList(String uploadUrl, List<String> blockIds, String contentType) throws IOException, InterruptedException {
        var xml = new StringBuilder(64 + blockIds.size() * 32);
        xml.append("<?xml version=\"1.0\" encoding=\"utf-8\"?><BlockList>");
        for (String id : blockIds) {
            xml.append("<Latest>").append(id).append("</Latest>");
        }
        xml.append("</BlockList>");

        var builder = HttpRequest.newBuilder()
                .uri(URI.create(appendQuery(uploadUrl, "comp=blocklist")))
                .timeout(TRANSFER_TIMEOUT)
                .header("Content-Type", "application/xml; charset=utf-8")
                .PUT(HttpRequest.BodyPublishers.ofString(xml.toString(), StandardCharsets.UTF_8));
        if (contentType != null && !contentType.isBlank()) {
            builder.header("x-ms-blob-content-type", contentType);
        }
        var response = httpClient.send(builder.build(), HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() != 201) {
            throw new RuntimeException("commit block list failed: status=" + response.statusCode() + ", body=" + response.body());
        }
    }

    @Override
    public void downloadObjectToFile(String container, String blobName, Path target) {
        var readSas = sasService.generateReadBlobSas(container, blobName, 10);
        try {
            var request = HttpRequest.newBuilder()
                    .uri(URI.create(readSas.uploadUrl()))
                    .timeout(TRANSFER_TIMEOUT)
                    .GET()
                    .build();
            var response = httpClient.send(request, HttpResponse.BodyHandlers.ofFile(target));
            if (response.statusCode() != 200) {
                throw new RuntimeException("download failed: status=" + response.statusCode() + ", container=" + container + ", blob=" + blobName);
            }
        } catch (IOException e) {
            deletePartialFileQuietly(target);
            throw new RuntimeException("failed to download blob: container=" + container + ", blob=" + blobName, e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            deletePartialFileQuietly(target);
            throw new RuntimeException("interrupted while downloading blob", e);
        }
        LOGGER.info("downloaded blob to file: container={}, blob={}, size={}", container, blobName, target.toFile().length());
    }

    @Override
    public ObjectMetadata headObject(String container, String blobName) {
        var readSas = sasService.generateReadBlobSas(container, blobName, 5);
        try {
            var request = HttpRequest.newBuilder()
                    .uri(URI.create(readSas.uploadUrl()))
                    .timeout(Duration.ofSeconds(30))
                    .method("HEAD", HttpRequest.BodyPublishers.noBody())
                    .build();
            var response = httpClient.send(request, HttpResponse.BodyHandlers.discarding());
            if (response.statusCode() != 200) {
                throw new RuntimeException("head failed: status=" + response.statusCode() + ", container=" + container + ", blob=" + blobName);
            }
            return new ObjectMetadata(
                    response.headers().firstValueAsLong("Content-Length").orElse(0L),
                    response.headers().firstValue("ETag").orElse(null),
                    response.headers().firstValue("Content-Type").orElse(null),
                    response.headers().firstValue("Last-Modified").orElse(null));
        } catch (IOException e) {
            throw new RuntimeException("failed to inspect blob: container=" + container + ", blob=" + blobName, e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new RuntimeException("interrupted while inspecting blob", e);
        }
    }

    @Override
    public boolean exists(String container, String blobName) {
        var readSas = sasService.generateReadBlobSas(container, blobName, 5);
        try {
            var request = HttpRequest.newBuilder()
                    .uri(URI.create(readSas.uploadUrl()))
                    .timeout(Duration.ofSeconds(30))
                    .method("HEAD", HttpRequest.BodyPublishers.noBody())
                    .build();
            var response = httpClient.send(request, HttpResponse.BodyHandlers.discarding());
            if (response.statusCode() == 200) return true;
            if (response.statusCode() == 404) return false;
            throw new RuntimeException("head failed: status=" + response.statusCode() + ", container=" + container + ", blob=" + blobName);
        } catch (IOException e) {
            throw new RuntimeException("failed to inspect blob: container=" + container + ", blob=" + blobName, e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new RuntimeException("interrupted while inspecting blob", e);
        }
    }

    @Override
    public void deleteObject(String container, String blobName) {
        var sas = sasService.generateDeleteBlobSas(container, blobName, 5);
        try {
            var request = HttpRequest.newBuilder()
                    .uri(URI.create(sas.uploadUrl()))
                    .timeout(Duration.ofSeconds(30))
                    .DELETE()
                    .build();
            var response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 202 && response.statusCode() != 404) {
                throw new RuntimeException("delete failed: status=" + response.statusCode() + ", body=" + response.body());
            }
            LOGGER.info("deleted blob: container={}, blob={}, status={}", container, blobName, response.statusCode());
        } catch (IOException e) {
            throw new RuntimeException("failed to delete blob: container=" + container + ", blob=" + blobName, e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new RuntimeException("interrupted while deleting blob", e);
        }
    }

    @Override
    public void copyObject(String sourceContainer, String sourceBlobName, String targetContainer, String targetBlobName) {
        var sourceSas = sasService.generateReadBlobSas(sourceContainer, sourceBlobName, 10);
        var targetSas = sasService.generateContainerSas(targetContainer, targetBlobName, 10);
        try {
            var request = HttpRequest.newBuilder()
                    .uri(URI.create(targetSas.uploadUrl()))
                    .timeout(TRANSFER_TIMEOUT)
                    .header("x-ms-copy-source", sourceSas.uploadUrl())
                    .header("x-ms-requires-sync", "true")
                    .header("x-ms-version", "2020-04-08")
                    .PUT(HttpRequest.BodyPublishers.noBody())
                    .build();
            var response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 201 && response.statusCode() != 202) {
                throw new RuntimeException("copy failed: status=" + response.statusCode()
                        + ", source=" + sourceContainer + "/" + sourceBlobName
                        + ", target=" + targetContainer + "/" + targetBlobName
                        + ", body=" + response.body());
            }
            var copyStatus = response.headers().firstValue("x-ms-copy-status").orElse(null);
            if (!"success".equalsIgnoreCase(copyStatus)) {
                throw new RuntimeException("copy did not complete synchronously: status=" + response.statusCode()
                        + ", copyStatus=" + copyStatus
                        + ", source=" + sourceContainer + "/" + sourceBlobName
                        + ", target=" + targetContainer + "/" + targetBlobName);
            }
            LOGGER.info("copied blob: source={}/{}, target={}/{}", sourceContainer, sourceBlobName, targetContainer, targetBlobName);
        } catch (IOException e) {
            throw new RuntimeException("failed to copy blob: source=" + sourceContainer + "/" + sourceBlobName
                    + ", target=" + targetContainer + "/" + targetBlobName + ", cause=" + describeException(e), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new RuntimeException("interrupted while copying blob", e);
        }
    }
}
