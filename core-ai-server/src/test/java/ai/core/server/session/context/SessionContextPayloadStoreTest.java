package ai.core.server.session.context;

import ai.core.llm.domain.Content;
import ai.core.llm.domain.Message;
import ai.core.llm.domain.RoleType;
import ai.core.server.blob.ObjectStorageService;
import ai.core.server.blob.ObjectStorageServiceResolver;
import ai.core.session.context.MessageSerializer;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * @author xander
 */
class SessionContextPayloadStoreTest {
    private static ObjectStorageServiceResolver resolver(ObjectStorageService storage, String artifactContainer) {
        return new ObjectStorageServiceResolver() {
            @Override
            public ObjectStorageService resolve() {
                return storage;
            }

            @Override
            public String artifactContainer() {
                return artifactContainer;
            }
        };
    }

    @Test
    void keepsSmallMessagesInline() {
        var fakeStorage = new InMemoryObjectStorageService();
        var store = new SessionContextPayloadStore(resolver(fakeStorage, "artifacts"));
        var message = Message.of(RoleType.TOOL, "short output", "read_file", "call_1", null);

        var payload = store.externalizeIfNeeded("s1", 1L, message);
        assertNull(payload.blobRef());
        assertEquals("short output", MessageSerializer.fromJson(payload.payloadJson()).getJoinedTextContent());
        assertTrue(fakeStorage.objects.isEmpty());
    }

    @Test
    void externalizesOversizedUtf8PayloadAndPreservesMultiPartContentOnCopyAndRead() {
        var fakeStorage = new InMemoryObjectStorageService();
        var store = new SessionContextPayloadStore(resolver(fakeStorage, "artifacts"));
        var largeCjk = "中".repeat(12_000);
        assertTrue(largeCjk.getBytes(StandardCharsets.UTF_8).length > SessionContextPayloadStore.BLOB_THRESHOLD_UTF8_BYTES);
        var message = Message.of(new Message.MessageRecord(
                RoleType.USER,
                List.of(Content.of(largeCjk), Content.of("[Video attachment hint]")),
                null, null, null, null));

        var payload = store.externalizeIfNeeded("s1", 5L, message);
        assertNotNull(payload.blobRef());
        assertTrue(payload.blobRef().startsWith("artifacts::" + SessionContextPayloadStore.BLOB_PREFIX + "s1/5-"));
        var inlineText = MessageSerializer.fromJson(payload.payloadJson()).getJoinedTextContent();
        assertTrue(inlineText == null || inlineText.isEmpty());

        var decoded = MessageSerializer.decodeExternalizedContent(store.readPayload(payload.blobRef()));
        assertEquals(2, decoded.size());
        assertEquals(largeCjk, decoded.get(0).text);
        assertEquals("[Video attachment hint]", decoded.get(1).text);

        var copiedRef = store.copyPayload(payload.blobRef(), "s2", 5L);
        assertNotEquals(payload.blobRef(), copiedRef);
        assertTrue(copiedRef.startsWith("artifacts::" + SessionContextPayloadStore.BLOB_PREFIX + "s2/5-"));
        var copiedDecoded = MessageSerializer.decodeExternalizedContent(store.readPayload(copiedRef));
        assertEquals(2, copiedDecoded.size());
        assertEquals(largeCjk, copiedDecoded.get(0).text);
        assertEquals(1, fakeStorage.copyInvocations);

        store.deletePayload(payload.blobRef());
        assertNull(store.readPayload(payload.blobRef()));
        assertEquals(largeCjk, MessageSerializer.decodeExternalizedContent(store.readPayload(copiedRef)).get(0).text);
    }

    @Test
    void fallsBackToInlineWhenStorageUnavailable() {
        var store = new SessionContextPayloadStore(resolver(null, "artifacts"));
        var large = "x".repeat(SessionContextPayloadStore.BLOB_THRESHOLD_UTF8_BYTES + 100);
        var message = Message.of(RoleType.TOOL, large, "read_file", "call_2", null);

        var payload = store.externalizeIfNeeded("s1", 2L, message);
        assertNull(payload.blobRef());
        assertEquals(large, MessageSerializer.fromJson(payload.payloadJson()).getJoinedTextContent());
    }

    private static final class InMemoryObjectStorageService implements ObjectStorageService {
        private final Map<String, byte[]> objects = new HashMap<>();
        private int copyInvocations;

        @Override
        public UploadCredential generateUploadCredential(String container, String blobName) {
            throw new UnsupportedOperationException();
        }

        @Override
        public DownloadCredential generateDownloadCredential(String container, String blobName) {
            throw new UnsupportedOperationException();
        }

        @Override
        public byte[] downloadObject(String container, String blobName) {
            var bytes = objects.get(key(container, blobName));
            if (bytes == null) throw new IllegalStateException("missing object");
            return bytes;
        }

        @Override
        public void uploadObject(String container, String blobName, Path file) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void uploadObject(String container, String blobName, byte[] data, String contentType) {
            objects.put(key(container, blobName), data.clone());
        }

        @Override
        public void downloadObjectToFile(String container, String blobName, Path target) {
            throw new UnsupportedOperationException();
        }

        @Override
        public ObjectMetadata headObject(String container, String blobName) {
            var bytes = objects.get(key(container, blobName));
            if (bytes == null) return null;
            return new ObjectMetadata((long) bytes.length, "etag", "text/plain", null);
        }

        @Override
        public boolean exists(String container, String blobName) {
            return objects.containsKey(key(container, blobName));
        }

        @Override
        public void deleteObject(String container, String blobName) {
            objects.remove(key(container, blobName));
        }

        @Override
        public void copyObject(String sourceContainer, String sourceBlobName, String targetContainer, String targetBlobName) {
            copyInvocations++;
            var data = downloadObject(sourceContainer, sourceBlobName);
            objects.put(key(targetContainer, targetBlobName), data.clone());
        }

        private String key(String container, String blobName) {
            return container + "/" + blobName;
        }
    }
}
