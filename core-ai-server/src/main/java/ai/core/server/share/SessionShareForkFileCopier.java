package ai.core.server.share;

import ai.core.server.blob.ObjectStorageService;
import ai.core.server.blob.ObjectStorageServiceResolver;
import ai.core.server.domain.AgentRunArtifact;
import ai.core.server.domain.FileRecord;
import ai.core.server.domain.SessionAttachmentRefRepository;
import ai.core.server.domain.SessionShare;
import ai.core.server.domain.SessionShareFile;
import ai.core.server.file.FileRecordStore;
import ai.core.server.file.FileService;
import core.framework.inject.Inject;
import core.framework.web.exception.ConflictException;
import core.framework.web.exception.ForbiddenException;
import core.framework.web.exception.NotFoundException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Verifies temporal allowlist eligibility, ownership, size, and ETag before independently copying
 * shared files and attachments into receiver-owned durable {@link FileRecord}s (never 24h TTL
 * session media), registering target blobs before copying for leak-free rollback cleanup.
 *
 * @author xander
 */
public class SessionShareForkFileCopier {
    private static final Logger LOGGER = LoggerFactory.getLogger(SessionShareForkFileCopier.class);
    private static final String ARTIFACT_PREFIX = "artifacts/";
    private static final String UNAVAILABLE = "[attachment unavailable]";

    static String rewriteSharedFileUrls(String text, String token, Map<String, String> urlByShareFileId) {
        if (text == null || token == null || text.isEmpty() || token.isEmpty()) return text;
        var pattern = Pattern.compile(Pattern.quote("/api/public/session-shares/" + token + "/files/")
                + "([^/?#\\s<>\\\"`\\\\]+)/content");
        var matcher = pattern.matcher(text);
        var out = new StringBuilder();
        while (matcher.find()) {
            var shareFileId = matcher.group(1);
            var replacement = urlByShareFileId.getOrDefault(shareFileId, UNAVAILABLE);
            matcher.appendReplacement(out, Matcher.quoteReplacement(replacement));
        }
        matcher.appendTail(out);
        return out.toString();
    }

    private static boolean validSize(Long size) {
        return size != null && size >= 0 && size <= SessionShareFileService.MAX_DOWNLOAD_BYTES;
    }

    private static ObjectStorageService.ObjectMetadata safeHead(ObjectStorageService storage,
                                                                String container, String blobName) {
        try {
            return storage.headObject(container, blobName);
        } catch (RuntimeException e) {
            LOGGER.debug("source shared object unavailable during head, container={}, blob={}",
                    container, blobName, e);
            return null;
        }
    }

    @Inject
    FileService fileService;
    @Inject
    FileRecordStore fileRecordStore;
    @Inject
    SessionAttachmentRefRepository attachmentRepository;
    @Inject
    ObjectStorageServiceResolver storageResolver;
    @Inject
    SessionShareProjection projection;

    PreparedShareFiles prepareCopies(SessionShare share, long anchorSeq, String targetUserId, ZonedDateTime now) {
        var urlByShareFileId = new LinkedHashMap<String, String>();
        var fileRecords = new ArrayList<FileRecord>();
        var artifacts = new ArrayList<AgentRunArtifact>();
        var copiedBlobs = new ArrayList<CopiedBlob>();
        var acc = new CopyAccumulator(targetUserId, now, urlByShareFileId, fileRecords, artifacts, copiedBlobs);
        try {
            if (share.files != null) {
                for (var file : share.files) {
                    if (file == null || file.firstMessageSeq == null || file.firstMessageSeq > anchorSeq) continue;
                    copySingleFile(share, file, acc);
                }
            }
            return new PreparedShareFiles(urlByShareFileId, fileRecords, artifacts, copiedBlobs);
        } catch (RuntimeException | Error e) {
            cleanupCopiedBlobs(copiedBlobs);
            throw e;
        }
    }

    void persistPrepared(PreparedShareFiles prepared) {
        if (prepared == null) return;
        for (var record : prepared.fileRecords()) {
            fileRecordStore.insert(record);
        }
    }

    void cleanupCopiedBlobs(PreparedShareFiles prepared) {
        if (prepared != null) cleanupCopiedBlobs(prepared.copiedBlobs());
    }

    private void cleanupCopiedBlobs(List<CopiedBlob> blobs) {
        if (blobs == null || blobs.isEmpty() || storageResolver == null) return;
        var storage = storageResolver.resolve();
        if (storage == null) return;
        for (var blob : blobs) {
            try {
                storage.deleteObject(blob.container(), blob.blobName());
            } catch (RuntimeException e) {
                LOGGER.warn("failed to clean up copied share-fork blob, container={}, blob={}",
                        blob.container(), blob.blobName(), e);
            }
        }
    }

    private void copySingleFile(SessionShare share, SessionShareFile file, CopyAccumulator acc) {
        if (file.fileId != null) {
            copyOwnedFileRecord(share, file, acc);
        } else if (file.attachmentRefId != null) {
            copyOwnedAttachment(share, file, acc);
        }
    }

    private void copyOwnedFileRecord(SessionShare share, SessionShareFile file, CopyAccumulator acc) {
        FileRecord source;
        try {
            source = fileService.getOwned(file.fileId, share.ownerUserId);
        } catch (NotFoundException | ForbiddenException ignored) {
            return;
        }
        if (source == null || !validSize(source.size)) return;
        if (!verifyFileRecordETagAndPresence(file, source)) return;

        var copy = new FileRecord();
        copy.id = UUID.randomUUID().toString();
        copy.userId = acc.targetUserId();
        copy.fileName = file.fileName != null ? file.fileName : source.fileName;
        copy.contentType = file.contentType != null ? file.contentType : source.contentType;
        copy.contentHash = source.contentHash;
        copy.size = source.size;
        copy.createdAt = acc.now();

        if (source.storagePath != null && source.storagePath.contains("/")) {
            var storage = storageResolver == null ? null : storageResolver.resolve();
            if (storage == null) return;
            int sep = source.storagePath.indexOf('/');
            var srcContainer = source.storagePath.substring(0, sep);
            var srcBlob = source.storagePath.substring(sep + 1);
            var targetContainer = storageResolver.artifactContainer();
            var targetBlob = ARTIFACT_PREFIX + copy.id + FileService.extension(copy.contentType);
            acc.copiedBlobs().add(new CopiedBlob(targetContainer, targetBlob));
            storage.copyObject(srcContainer, srcBlob, targetContainer, targetBlob);
            copy.storagePath = targetContainer + "/" + targetBlob;
        } else if (source.data != null) {
            copy.data = source.data;
        } else {
            return;
        }

        acc.fileRecords().add(copy);
        acc.urlByShareFileId().put(file.id, "/api/files/" + copy.id + "/content");
        acc.artifacts().add(toRunArtifact(copy, file, share));
    }

    private boolean verifyFileRecordETagAndPresence(SessionShareFile file, FileRecord source) {
        boolean hasFileETag = file.sourceETag != null && !file.sourceETag.isBlank();
        boolean hasContentHash = source.contentHash != null && !source.contentHash.isBlank();
        if (storageResolver != null && source.storagePath != null && source.storagePath.contains("/")) {
            var storage = storageResolver.resolve();
            if (storage == null) return false;
            int sep = source.storagePath.indexOf('/');
            var meta = safeHead(storage, source.storagePath.substring(0, sep), source.storagePath.substring(sep + 1));
            if (meta == null) return false;
            if (hasFileETag && !hasContentHash && !file.sourceETag.equals(meta.etag())) {
                throw new ConflictException("shared file has changed");
            }
        }
        if (hasFileETag && hasContentHash && !file.sourceETag.equals(source.contentHash)) {
            throw new ConflictException("shared file has changed");
        }
        return true;
    }

    private void copyOwnedAttachment(SessionShare share, SessionShareFile file, CopyAccumulator acc) {
        var ref = attachmentRepository.findOwned(file.attachmentRefId, share.sessionId, share.ownerUserId);
        if (ref == null || !Objects.equals(file.container, ref.container)
                || !Objects.equals(file.blobName, ref.blobName)) {
            return;
        }
        var storage = storageResolver == null ? null : storageResolver.resolve();
        if (storage == null) return;
        var meta = safeHead(storage, ref.container, ref.blobName);
        if (meta == null || !validSize(meta.sizeBytes())) return;
        if (ref.sourceETag != null && !ref.sourceETag.equals(meta.etag())) {
            throw new ConflictException("shared file has changed");
        }
        if (file.sourceETag != null && !file.sourceETag.equals(meta.etag())) {
            throw new ConflictException("shared file has changed");
        }
        var contentType = file.contentType != null ? file.contentType : ref.contentType;
        var copy = new FileRecord();
        copy.id = UUID.randomUUID().toString();
        copy.userId = acc.targetUserId();
        copy.fileName = file.fileName != null ? file.fileName : ref.fileName;
        copy.contentType = contentType;
        copy.size = meta.sizeBytes();
        copy.createdAt = acc.now();

        var targetContainer = storageResolver.artifactContainer();
        var targetBlob = ARTIFACT_PREFIX + copy.id + FileService.extension(contentType);
        acc.copiedBlobs().add(new CopiedBlob(targetContainer, targetBlob));
        storage.copyObject(ref.container, ref.blobName, targetContainer, targetBlob);
        copy.storagePath = targetContainer + "/" + targetBlob;
        acc.fileRecords().add(copy);
        acc.urlByShareFileId().put(file.id, "/api/files/" + copy.id + "/content");
        acc.artifacts().add(toRunArtifact(copy, file, share));
    }

    private AgentRunArtifact toRunArtifact(FileRecord record, SessionShareFile file, SessionShare share) {
        var artifact = new AgentRunArtifact();
        artifact.fileId = record.id;
        artifact.fileName = record.fileName;
        artifact.contentType = record.contentType;
        artifact.size = record.size;
        artifact.title = projection == null ? file.title : projection.text(file.title, share);
        artifact.description = projection == null ? file.description : projection.text(file.description, share);
        return artifact;
    }

    record CopiedBlob(String container, String blobName) { }

    record PreparedShareFiles(Map<String, String> urlByShareFileId, List<FileRecord> fileRecords,
                              List<AgentRunArtifact> artifacts, List<CopiedBlob> copiedBlobs) {
        int importedCount() {
            return urlByShareFileId.size();
        }
    }

    private record CopyAccumulator(String targetUserId, ZonedDateTime now,
                                   Map<String, String> urlByShareFileId, List<FileRecord> fileRecords,
                                   List<AgentRunArtifact> artifacts, List<CopiedBlob> copiedBlobs) { }
}
