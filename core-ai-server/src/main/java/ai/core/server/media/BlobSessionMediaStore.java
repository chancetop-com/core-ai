package ai.core.server.media;

import ai.core.media.MediaHash;
import ai.core.media.MediaLimitExceededException;
import ai.core.media.MediaRef;
import ai.core.media.MediaRefKind;
import ai.core.media.MediaStoreLimits;
import ai.core.media.MediaStoreStats;
import ai.core.media.SessionMediaKey;
import ai.core.media.SessionMediaStore;
import ai.core.server.blob.ObjectStorageService;
import ai.core.server.blob.ObjectStorageServiceResolver;
import ai.core.server.domain.ChatMessage;
import ai.core.server.domain.SessionAttachmentRef;
import ai.core.server.domain.SessionAttachmentRefRepository;
import ai.core.server.util.ImageJpegCodec;
import ai.core.utils.ImageDownscaler;
import ai.core.utils.ImageFormats;
import ai.core.utils.JsonUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Server media store: bytes live in the multimodal object-storage container, the index is the same
 * {@code session_attachment_ref} collection used by uploads. Owners are checked on every read. What the
 * store wrote itself ({@code kind=MEDIA}) counts towards {@link MediaStoreLimits#MAX_SESSION_BYTES} and
 * expires after {@link MediaStoreLimits#TTL}. A picture the user uploaded ({@code kind=IMAGE}) is only read
 * here: share links and the sandbox copy use the same file, so it neither counts nor expires.
 *
 * @author core-ai
 */
public class BlobSessionMediaStore implements SessionMediaStore {
    private static final Logger LOGGER = LoggerFactory.getLogger(BlobSessionMediaStore.class);
    static final String BLOB_PREFIX = "ai/session-media/";

    private static ObjectStorageService.ObjectMetadata head(ObjectStorageService storage, String container, String blobName) {
        try {
            return storage.headObject(container, blobName);
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** GIF, BMP and TIFF are refused by some or all models; the first frame as a JPEG is what every one of them reads. */
    private static byte[] forModel(byte[] upload) {
        var format = ImageFormats.detect(upload);
        if (format == null || "png".equals(format) || "jpeg".equals(format) || "webp".equals(format)) return upload;
        var jpeg = ImageJpegCodec.downscale(upload, ImageDownscaler.MAX_EDGE, ImageDownscaler.JPEG_QUALITY);
        return jpeg == null ? upload : jpeg;
    }

    private static boolean readable(SessionAttachmentRef reference) {
        return reference != null
                && (SessionAttachmentRef.KIND_MEDIA.equals(reference.kind) || SessionAttachmentRef.KIND_IMAGE.equals(reference.kind));
    }

    private static MediaRef toRef(SessionAttachmentRef reference) {
        return MediaRef.blob(reference.id, reference.container, reference.blobName, reference.contentType,
                        format(reference.contentType), reference.sourceSizeBytes)
                .etag(reference.sourceETag)
                .displayName(reference.fileName)
                .source("session media");
    }

    static String blobName(String sessionId, String sha256, String extension) {
        return BLOB_PREFIX + sessionId + "/" + sha256 + "." + extension;
    }

    static String extension(String mediaType) {
        if (mediaType == null || mediaType.isBlank()) return "bin";
        var normalized = mediaType.toLowerCase(java.util.Locale.ROOT);
        if ("image/jpeg".equals(normalized)) return "jpg";
        var slash = normalized.indexOf('/');
        return slash < 0 ? normalized : normalized.substring(slash + 1);
    }

    static String format(String mediaType) {
        var extension = extension(mediaType);
        return "jpg".equals(extension) ? "jpeg" : extension;
    }

    private final ObjectStorageServiceResolver storageResolver;
    private final SessionAttachmentRefRepository repository;
    private final AtomicLong missed = new AtomicLong();
    private final AtomicLong evicted = new AtomicLong();

    public BlobSessionMediaStore(ObjectStorageServiceResolver storageResolver, SessionAttachmentRefRepository repository) {
        this.storageResolver = storageResolver;
        this.repository = repository;
    }

    @Override
    public MediaRef put(SessionMediaKey key, byte[] bytes, String mediaType, String displayName, String source) {
        if (bytes == null || bytes.length == 0) throw new IllegalArgumentException("media bytes are required");
        if (bytes.length > MediaStoreLimits.MAX_IMAGE_BYTES) {
            throw new MediaLimitExceededException("image exceeds the per-object budget", MediaStoreLimits.MAX_IMAGE_BYTES, bytes.length);
        }
        var storage = requireStorage();
        var container = container();
        var sha256 = MediaHash.sha256(bytes);
        var blobName = blobName(key.sessionId(), sha256, extension(mediaType));
        var current = sessionBytes(key);
        if (current + bytes.length > MediaStoreLimits.MAX_SESSION_BYTES) {
            throw new MediaLimitExceededException("session media store exceeds its budget", MediaStoreLimits.MAX_SESSION_BYTES, current + bytes.length);
        }
        var existing = repository.findBySource(key.sessionId(), key.userId(), container, blobName);
        if (existing != null) return toRef(existing);
        storage.uploadObject(container, blobName, bytes, mediaType);
        var metadata = head(storage, container, blobName);
        var reference = new SessionAttachmentRef();
        reference.id = "media_" + UUID.randomUUID();
        reference.sessionId = key.sessionId();
        reference.userId = key.userId();
        reference.container = container;
        reference.blobName = blobName;
        reference.fileName = displayName;
        reference.kind = SessionAttachmentRef.KIND_MEDIA;
        reference.contentType = mediaType;
        reference.sourceSizeBytes = (long) bytes.length;
        reference.sourceETag = metadata == null ? null : metadata.etag();
        reference.createdAt = ZonedDateTime.now();
        repository.insert(reference);
        return MediaRef.blob(reference.id, container, blobName, mediaType, format(mediaType), (long) bytes.length)
                .sha256(sha256)
                .etag(reference.sourceETag)
                .displayName(displayName)
                .source(source);
    }

    @Override
    public MediaRef register(SessionMediaKey key, MediaRef existing) {
        if (existing == null) throw new IllegalArgumentException("media ref is required");
        existing.validate();
        if (existing.kind != MediaRefKind.BLOB) throw new IllegalArgumentException("server media store only registers blob refs");
        var container = container();
        if (!container.equals(existing.container) || !existing.blobName.startsWith("ai/")) {
            throw new IllegalArgumentException("media ref does not belong to the multimodal container");
        }
        var reference = findReadable(key, existing);
        if (reference == null) {
            reference = new SessionAttachmentRef();
            reference.id = "image_" + UUID.randomUUID();
            reference.sessionId = key.sessionId();
            reference.userId = key.userId();
            reference.container = existing.container;
            reference.blobName = existing.blobName;
            reference.fileName = existing.displayName;
            reference.kind = SessionAttachmentRef.KIND_IMAGE;
            reference.contentType = existing.mediaType;
            reference.sourceSizeBytes = existing.sizeBytes;
            reference.sourceETag = existing.etag;
            reference.createdAt = ZonedDateTime.now();
            repository.insert(reference);
        }
        return toRef(reference);
    }

    @Override
    public Optional<MediaRef> find(SessionMediaKey key, String mediaId) {
        if (mediaId == null) return Optional.empty();
        var reference = repository.findOwned(mediaId, key.sessionId(), key.userId());
        if (reference == null || !SessionAttachmentRef.KIND_MEDIA.equals(reference.kind)) return Optional.empty();
        return Optional.of(toRef(reference));
    }

    @Override
    public Optional<byte[]> read(SessionMediaKey key, MediaRef ref) {
        if (ref == null || ref.id == null) return Optional.empty();
        var reference = repository.findOwned(ref.id, key.sessionId(), key.userId());
        // before 2.0.550 a conversation could keep the id of the sandbox record of a picture instead
        if (!readable(reference)) reference = findReadable(key, ref);
        if (reference == null) {
            missed.incrementAndGet();
            return Optional.empty();
        }
        if (!reference.container.equals(ref.container) || !reference.blobName.equals(ref.blobName)) {
            missed.incrementAndGet();
            return Optional.empty();
        }
        if (expired(reference)) {
            deleteObject(reference);
            missed.incrementAndGet();
            return Optional.empty();
        }
        try {
            var storage = requireStorage();
            var metadata = head(storage, reference.container, reference.blobName);
            if (metadata != null && metadata.sizeBytes() != null && metadata.sizeBytes() > MediaStoreLimits.MAX_IMAGE_BYTES) {
                missed.incrementAndGet();
                return Optional.empty();
            }
            var bytes = storage.downloadObject(reference.container, reference.blobName);
            return Optional.of(SessionAttachmentRef.KIND_IMAGE.equals(reference.kind) ? forModel(bytes) : bytes);
        } catch (RuntimeException e) {
            LOGGER.warn("failed to read a session media object: id={}, error={}", reference.id, e.getMessage());
            missed.incrementAndGet();
            return Optional.empty();
        }
    }

    @Override
    public void deleteSession(String sessionId) {
        // the caller only knows the session, not the user; both ownership columns still guard the read path
        LOGGER.debug("deleteSession is handled per object by the maintenance sweep: sessionId={}", sessionId);
    }

    @Override
    public MediaStoreStats stats() {
        return new MediaStoreStats(0, 0, missed.get(), evicted.get());
    }

    /** Deletes one expired object together with its index row. */
    public boolean deleteExpired(SessionAttachmentRef reference) {
        if (!expired(reference)) return false;
        deleteObject(reference);
        return true;
    }

    public PreparedMediaCopy prepareCopyForFork(String sourceSessionId, String targetSessionId, String userId,
                                                Set<String> refIds) {
        if (refIds == null || refIds.isEmpty()) {
            return new PreparedMediaCopy(Map.of(), Map.of(), List.of());
        }
        var storage = storageResolver != null ? storageResolver.resolve() : null;
        var targetContainer = storageResolver != null ? storageResolver.multimodalContainer() : null;
        if (storage == null || targetContainer == null) {
            return new PreparedMediaCopy(Map.of(), Map.of(), List.of());
        }
        var idMap = new LinkedHashMap<String, String>();
        var refMap = new LinkedHashMap<String, SessionAttachmentRef>();
        var preparedRefs = new ArrayList<SessionAttachmentRef>();
        try {
            for (var oldRefId : refIds) {
                var sourceRef = repository.findOwned(oldRefId, sourceSessionId, userId);
                if (!copyableForFork(storage, sourceRef)) continue;
                var copied = copySingleRefForFork(storage, targetContainer, targetSessionId, userId, sourceRef, preparedRefs);
                idMap.put(oldRefId, copied.id);
                refMap.put(oldRefId, copied);
            }
            return new PreparedMediaCopy(Map.copyOf(idMap), Map.copyOf(refMap), List.copyOf(preparedRefs));
        } catch (RuntimeException e) {
            cleanupCopiedBlobs(preparedRefs);
            throw e;
        }
    }

    private boolean copyableForFork(ObjectStorageService storage, SessionAttachmentRef sourceRef) {
        if (sourceRef == null) return false;
        if (SessionAttachmentRef.KIND_MEDIA.equals(sourceRef.kind)) return !expired(sourceRef);
        // nothing here keeps an upload alive, and one that is gone must not fail the fork
        if (SessionAttachmentRef.KIND_IMAGE.equals(sourceRef.kind)) return storage.exists(sourceRef.container, sourceRef.blobName);
        return SessionAttachmentRef.KIND_VIDEO.equals(sourceRef.kind);
    }

    private SessionAttachmentRef copySingleRefForFork(ObjectStorageService storage, String targetContainer,
                                                      String targetSessionId, String userId,
                                                      SessionAttachmentRef sourceRef,
                                                      List<SessionAttachmentRef> preparedRefs) {
        var newId = sourceRef.kind.toLowerCase(java.util.Locale.ROOT) + "_" + UUID.randomUUID();
        var newBlobName = BLOB_PREFIX + targetSessionId + "/" + UUID.randomUUID() + "." + extension(sourceRef.contentType);
        var copied = new SessionAttachmentRef();
        copied.id = newId;
        copied.sessionId = targetSessionId;
        copied.userId = userId;
        copied.container = targetContainer;
        copied.blobName = newBlobName;
        copied.fileName = sourceRef.fileName;
        copied.kind = sourceRef.kind;
        copied.fileId = sourceRef.fileId;
        copied.contentType = sourceRef.contentType;
        copied.sourceSizeBytes = sourceRef.sourceSizeBytes;
        copied.sourceETag = sourceRef.sourceETag;
        copied.createdAt = ZonedDateTime.now();
        preparedRefs.add(copied);
        storage.copyObject(sourceRef.container, sourceRef.blobName, targetContainer, newBlobName);
        var metadata = head(storage, targetContainer, newBlobName);
        if (metadata != null && metadata.sizeBytes() != null) copied.sourceSizeBytes = metadata.sizeBytes();
        if (metadata != null && metadata.etag() != null) copied.sourceETag = metadata.etag();
        return copied;
    }

    /**
     * The messages a fork takes over name files in the sandbox of the source, while its own sandbox starts empty. With
     * the records of those files it gets them too, in the same places, as soon as it starts. The records keep their
     * time: of two uploads to one place the later one counts, unless it came after the fork point.
     */
    public void carrySandboxFilesOver(String sourceSessionId, String targetSessionId, String userId, List<ChatMessage> messages) {
        var forkPoint = messages.isEmpty() ? null : messages.getLast().createdAt;
        for (var file : repository.findSandboxAttachments(sourceSessionId, userId)) {
            if (forkPoint != null && file.createdAt != null && file.createdAt.isAfter(forkPoint)) continue;
            if (file.targetPath == null || messages.stream().noneMatch(message -> message.content != null && message.content.contains(file.targetPath))) continue;
            var copy = JsonUtil.fromJson(SessionAttachmentRef.class, JsonUtil.toJson(file));
            copy.id = "sandbox_" + UUID.randomUUID();
            copy.sessionId = targetSessionId;
            repository.insert(copy);
        }
    }

    public void insertPreparedRefs(List<SessionAttachmentRef> refs) {
        if (refs == null || refs.isEmpty()) return;
        for (var ref : refs) {
            repository.insert(ref);
        }
    }

    public void cleanupCopiedBlobs(List<SessionAttachmentRef> refs) {
        if (refs == null || refs.isEmpty()) return;
        var storage = storageResolver != null ? storageResolver.resolve() : null;
        if (storage == null) return;
        for (var ref : refs) {
            try {
                storage.deleteObject(ref.container, ref.blobName);
            } catch (RuntimeException e) {
                LOGGER.warn("failed to clean up copied fork media blob, id={}, error={}", ref.id, e.getMessage());
            }
        }
    }

    private SessionAttachmentRef findReadable(SessionMediaKey key, MediaRef ref) {
        return repository.findAllBySource(key.sessionId(), key.userId(), ref.container, ref.blobName).stream()
                .filter(BlobSessionMediaStore::readable).findFirst().orElse(null);
    }

    private void deleteObject(SessionAttachmentRef reference) {
        try {
            var storage = requireStorage();
            storage.deleteObject(reference.container, reference.blobName);
        } catch (RuntimeException e) {
            LOGGER.warn("failed to delete a session media object: id={}, error={}", reference.id, e.getMessage());
        }
        repository.delete(reference.id);
        evicted.addAndGet(reference.sourceSizeBytes == null ? 0 : reference.sourceSizeBytes);
    }

    private long sessionBytes(SessionMediaKey key) {
        long total = 0;
        List<SessionAttachmentRef> objects = repository.findOwnedMedia(key.sessionId(), key.userId());
        for (var object : objects) {
            if (expired(object)) continue;
            total += object.sourceSizeBytes == null ? 0 : object.sourceSizeBytes;
        }
        return total;
    }

    private boolean expired(SessionAttachmentRef reference) {
        return reference.createdAt != null && SessionAttachmentRef.KIND_MEDIA.equals(reference.kind)
                && reference.createdAt.plus(MediaStoreLimits.TTL).isBefore(ZonedDateTime.now());
    }

    private String container() {
        var container = storageResolver.multimodalContainer();
        if (container == null) throw new IllegalStateException("multimodal object storage is not configured");
        return container;
    }

    private ObjectStorageService requireStorage() {
        var storage = storageResolver.resolve();
        if (storage == null) throw new IllegalStateException("object storage is not configured");
        return storage;
    }

    public record PreparedMediaCopy(Map<String, String> mediaIdMap,
                                    Map<String, SessionAttachmentRef> copiedByOldId,
                                    List<SessionAttachmentRef> preparedRefs) { }
}
