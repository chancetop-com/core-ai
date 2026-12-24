package ai.core.server.session.context;

import ai.core.llm.domain.Content;
import ai.core.llm.domain.Message;
import ai.core.server.blob.ObjectStorageService;
import ai.core.server.blob.ObjectStorageServiceResolver;
import ai.core.session.context.MessageSerializer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;

/**
 * Externalizes oversized session LLM context payloads to object storage under a dedicated non-expiring prefix.
 *
 * @author xander
 */
public class SessionContextPayloadStore {
    public static final int BLOB_THRESHOLD_UTF8_BYTES = 32 * 1024;
    public static final String BLOB_PREFIX = "ai/session-context-payloads/";
    private static final String CONTAINER_SEPARATOR = "::";
    private static final String CONTENT_TYPE = "text/plain; charset=utf-8";
    private static final Logger LOGGER = LoggerFactory.getLogger(SessionContextPayloadStore.class);

    private static String encodeRef(String container, String blobName) {
        return container + CONTAINER_SEPARATOR + blobName;
    }

    private static BlobRef decodeRef(String blobRef) {
        if (blobRef == null || blobRef.isBlank()) return null;
        int idx = blobRef.indexOf(CONTAINER_SEPARATOR);
        if (idx <= 0 || idx + CONTAINER_SEPARATOR.length() >= blobRef.length()) return null;
        return new BlobRef(blobRef.substring(0, idx), blobRef.substring(idx + CONTAINER_SEPARATOR.length()));
    }

    private final ObjectStorageServiceResolver storageResolver;

    public SessionContextPayloadStore(ObjectStorageServiceResolver storageResolver) {
        this.storageResolver = storageResolver;
    }

    public ExternalizedPayload externalizeIfNeeded(String sessionId, long seq, Message message) {
        var copy = MessageSerializer.deepCopy(message);
        if (!MessageSerializer.isTextOnly(copy) || MessageSerializer.textUtf8ByteLength(copy) <= BLOB_THRESHOLD_UTF8_BYTES) {
            return new ExternalizedPayload(MessageSerializer.toJson(copy), null);
        }
        var storage = resolveStorage();
        if (storage == null) {
            return new ExternalizedPayload(MessageSerializer.toJson(copy), null);
        }
        var container = storageResolver.artifactContainer();
        var blobName = blobName(sessionId, seq);
        var encoded = MessageSerializer.encodeExternalizedContent(copy.content);
        try {
            storage.uploadObject(container, blobName, encoded.getBytes(StandardCharsets.UTF_8), CONTENT_TYPE);
            copy.content = List.of(Content.of(""));
            return new ExternalizedPayload(MessageSerializer.toJson(copy), encodeRef(container, blobName));
        } catch (RuntimeException e) {
            LOGGER.warn("failed to externalize session context payload, keeping inline, sessionId={}, seq={}",
                    sessionId, seq, e);
            return new ExternalizedPayload(MessageSerializer.toJson(copy), null);
        }
    }

    public String readPayload(String blobRef) {
        var ref = decodeRef(blobRef);
        if (ref == null) return null;
        var storage = resolveStorage();
        if (storage == null) return null;
        try {
            var bytes = storage.downloadObject(ref.container(), ref.blobName());
            return bytes == null ? null : new String(bytes, StandardCharsets.UTF_8);
        } catch (RuntimeException e) {
            LOGGER.warn("failed to read session context payload blob: ref={}", blobRef, e);
            return null;
        }
    }

    public String copyPayload(String sourceBlobRef, String targetSessionId, long targetSeq) {
        return copyPayload(sourceBlobRef, targetSessionId, targetSeq, null);
    }

    public String copyPayload(String sourceBlobRef, String targetSessionId, long targetSeq,
                              List<String> registeredRefs) {
        var ref = decodeRef(sourceBlobRef);
        if (ref == null) throw new IllegalArgumentException("invalid session context blob ref: " + sourceBlobRef);
        var storage = resolveStorage();
        if (storage == null) throw new IllegalStateException("object storage is not configured");
        var targetContainer = storageResolver.artifactContainer();
        var targetBlobName = blobName(targetSessionId, targetSeq);
        var targetRef = encodeRef(targetContainer, targetBlobName);
        if (registeredRefs != null) registeredRefs.add(targetRef);
        storage.copyObject(ref.container(), ref.blobName(), targetContainer, targetBlobName);
        return targetRef;
    }

    public void deletePayload(String blobRef) {
        var ref = decodeRef(blobRef);
        if (ref == null) return;
        var storage = resolveStorage();
        if (storage == null) return;
        try {
            storage.deleteObject(ref.container(), ref.blobName());
        } catch (RuntimeException e) {
            LOGGER.warn("failed to delete session context payload blob: ref={}", blobRef, e);
        }
    }

    private ObjectStorageService resolveStorage() {
        return storageResolver == null ? null : storageResolver.resolve();
    }

    private String blobName(String sessionId, long seq) {
        return BLOB_PREFIX + sessionId + "/" + seq + "-" + UUID.randomUUID() + ".txt";
    }

    public record ExternalizedPayload(String payloadJson, String blobRef) {
    }

    private record BlobRef(String container, String blobName) {
    }
}
