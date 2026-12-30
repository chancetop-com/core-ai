package ai.core.server.media;

import ai.core.agent.ExecutionContext;
import ai.core.agent.internal.AgentHelper;
import ai.core.llm.domain.Content;
import ai.core.media.MediaHydrator;
import ai.core.media.MediaRef;
import ai.core.media.SessionMediaKey;
import ai.core.media.SessionMediaStore;
import ai.core.server.blob.ObjectStorageService;
import ai.core.server.blob.ObjectStorageServiceResolver;
import ai.core.server.domain.ChatMessage;
import ai.core.server.domain.SessionAttachmentRef;
import ai.core.server.domain.SessionAttachmentRefRepository;
import ai.core.server.messaging.ChatMessageAttachments;
import ai.core.utils.ImageFormats;
import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Path;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * @author core-ai
 */
class BlobSessionMediaStoreTest {
    private static final SessionMediaKey KEY = new SessionMediaKey("session-1", "user-1");
    private static final String UPLOAD = "ai/conv/session-1/photo.jpg";
    private static final byte[] JPEG = {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0, 1, 2, 3};

    private static MediaRef uploadRef() {
        return MediaRef.blob(null, "multimodal", UPLOAD, "image/jpeg", "jpeg", (long) JPEG.length).displayName("photo.jpg");
    }

    private static SessionAttachmentRef uploadRecord(String id, String kind) {
        var reference = new SessionAttachmentRef();
        reference.id = id;
        reference.sessionId = KEY.sessionId();
        reference.userId = KEY.userId();
        reference.container = "multimodal";
        reference.blobName = UPLOAD;
        reference.kind = kind;
        reference.contentType = "image/jpeg";
        reference.sourceSizeBytes = (long) JPEG.length;
        reference.createdAt = ZonedDateTime.now();
        return reference;
    }

    private final FakeStorage storage = new FakeStorage();
    private final FakeRepository repository = new FakeRepository();
    private final BlobSessionMediaStore store = new BlobSessionMediaStore(new FakeResolver(storage), repository);

    @Test
    void uploadsIndexesAndReadsAnObject() {
        var ref = store.put(KEY, new byte[]{1, 2, 3}, "image/png", "photo.png", "attachment");

        assertEquals(SessionAttachmentRef.KIND_MEDIA, repository.media.getFirst().kind);
        assertTrue(repository.media.getFirst().blobName.startsWith(BlobSessionMediaStore.BLOB_PREFIX));
        assertArrayEquals(new byte[]{1, 2, 3}, store.read(KEY, ref).orElseThrow());
        assertEquals("photo.png", store.find(KEY, ref.id).orElseThrow().displayName);
    }

    @Test
    void registersAnUploadBlobOnlyOnce() {
        var upload = MediaRef.blob(null, "multimodal", "ai/uploads/photo.png", "image/png", "png", 3L)
                .etag("etag-1")
                .displayName("photo.png")
                .source("upload");

        var first = store.register(KEY, upload);
        var second = store.register(KEY, upload);

        assertEquals(first.id, second.id);
        assertEquals(1, repository.media.size());
        assertEquals("image/png", first.mediaType);
    }

    @Test
    void aPictureSentInChatReachesTheModel() {
        storage.objects.put(UPLOAD, JPEG);
        var sent = new ChatMessageAttachments(null, new FakeResolver(storage), repository).contents(
                Map.of("multimodalAttachments", List.of(Map.of("type", "IMAGE", "container", "multimodal", "blobName", UPLOAD,
                        "contentType", "image/jpeg", "fileName", "photo.jpg"))), KEY.sessionId(), KEY.userId());
        var context = ExecutionContext.builder().sessionId(KEY.sessionId()).userId(KEY.userId())
                .customVariable(SessionMediaStore.CONTEXT_KEY, store).build();
        context.setAttachedContents(sent);

        var request = MediaHydrator.hydrate(List.of(AgentHelper.buildUserMessage("what is this", context)), store, KEY);

        var picture = request.getFirst().content.getLast();
        assertEquals(Content.ContentType.IMAGE_URL, picture.type, () -> "the model got: " + picture.text);
        assertEquals("data:image/jpeg;base64," + Base64.getEncoder().encodeToString(JPEG), picture.imageUrl.url);
    }

    @Test
    void readsAnUploadThatIsAlsoASandboxFile() {
        storage.objects.put(UPLOAD, JPEG);
        repository.insert(uploadRecord("sandbox_1", SessionAttachmentRef.KIND_SANDBOX));
        repository.insert(uploadRecord("image_1", SessionAttachmentRef.KIND_IMAGE));

        var ref = store.register(KEY, uploadRef());

        assertEquals("image_1", ref.id);
        assertArrayEquals(JPEG, store.read(KEY, ref).orElseThrow());
    }

    @Test
    void readsAPictureWhoseConversationKeptTheIdOfItsSandboxRecord() {
        storage.objects.put(UPLOAD, JPEG);
        repository.insert(uploadRecord("sandbox_1", SessionAttachmentRef.KIND_SANDBOX));
        repository.insert(uploadRecord("image_1", SessionAttachmentRef.KIND_IMAGE));
        var kept = uploadRef();
        kept.id = "sandbox_1";

        assertArrayEquals(JPEG, store.read(KEY, kept).orElseThrow());
    }

    @Test
    void handsOverPicturesThatSomeModelsRefuseAsJpeg() throws IOException {
        for (var format : List.of("gif", "bmp")) {
            var picture = new ByteArrayOutputStream();
            assertTrue(ImageIO.write(new BufferedImage(8, 8, BufferedImage.TYPE_INT_RGB), format, picture));
            storage.objects.put(UPLOAD, picture.toByteArray());

            var read = store.read(KEY, store.register(KEY, uploadRef())).orElseThrow();

            assertEquals("jpeg", ImageFormats.detect(read), format);
            assertArrayEquals(picture.toByteArray(), storage.objects.get(UPLOAD), "the upload stays as it is");
        }
    }

    @Test
    void neverDeletesAnUploadPastTheTtl() {
        storage.objects.put(UPLOAD, JPEG);
        var ref = store.register(KEY, uploadRef());
        repository.media.getFirst().createdAt = ZonedDateTime.now().minusHours(25);

        assertFalse(store.deleteExpired(repository.media.getFirst()));
        assertArrayEquals(JPEG, store.read(KEY, ref).orElseThrow());
        assertTrue(storage.objects.containsKey(UPLOAD));
    }

    @Test
    void aForkGetsItsOwnCopyOfAnUpload() {
        storage.objects.put(UPLOAD, JPEG);
        var ref = store.register(KEY, uploadRef());

        var copy = store.prepareCopyForFork(KEY.sessionId(), "session-2", KEY.userId(), Set.of(ref.id));
        store.insertPreparedRefs(copy.preparedRefs());

        var copied = copy.copiedByOldId().get(ref.id);
        assertTrue(copied.blobName.startsWith(BlobSessionMediaStore.BLOB_PREFIX + "session-2/"));
        var forkRef = MediaRef.blob(copied.id, copied.container, copied.blobName, copied.contentType, "jpeg", copied.sourceSizeBytes);
        assertArrayEquals(JPEG, store.read(new SessionMediaKey("session-2", KEY.userId()), forkRef).orElseThrow());
    }

    @Test
    void aForkLeavesOutAnUploadWhoseFileIsGone() {
        var ref = store.register(KEY, uploadRef());

        var copy = store.prepareCopyForFork(KEY.sessionId(), "session-2", KEY.userId(), Set.of(ref.id));

        assertTrue(copy.mediaIdMap().isEmpty());
        assertTrue(copy.preparedRefs().isEmpty());
    }

    @Test
    void aStorageErrorFailsTheForkInsteadOfLosingAPicture() {
        storage.objects.put(UPLOAD, JPEG);
        var ref = store.register(KEY, uploadRef());
        storage.failing = true;

        assertThrows(IllegalStateException.class,
                () -> store.prepareCopyForFork(KEY.sessionId(), "session-2", KEY.userId(), Set.of(ref.id)));
    }

    @Test
    void aForkBringsTheSandboxFilesItsMessagesName() {
        var named = uploadRecord("sandbox_1", SessionAttachmentRef.KIND_SANDBOX);
        named.targetPath = "/workspace/attachments/session-1/photo.jpg";
        var later = uploadRecord("sandbox_2", SessionAttachmentRef.KIND_SANDBOX);
        later.targetPath = "/tmp/later.xlsx";
        repository.insert(named);
        repository.insert(later);
        var message = new ChatMessage();
        message.content = "crop it [Image 1 -> /workspace/attachments/session-1/photo.jpg]";

        store.carrySandboxFilesOver(KEY.sessionId(), "session-2", KEY.userId(), List.of(message, new ChatMessage()));

        var carried = repository.findSandboxAttachments("session-2", KEY.userId());
        assertEquals(List.of(named.targetPath), carried.stream().map(file -> file.targetPath).toList());
        assertEquals(UPLOAD, carried.getFirst().blobName);
        assertEquals(2, repository.findSandboxAttachments(KEY.sessionId(), KEY.userId()).size());
    }

    @Test
    void aForkGetsTheVersionOfAFileThatItsMessagesTalkAbout() {
        var start = ZonedDateTime.now().minusHours(1);
        for (var version = 1; version <= 3; version++) {
            var file = uploadRecord("sandbox_" + version, SessionAttachmentRef.KIND_SANDBOX);
            file.targetPath = "/tmp/report.xlsx";
            file.blobName = "uploads/version-" + version + ".xlsx";
            file.createdAt = start.plusMinutes(version);
            repository.insert(file);
        }
        var message = new ChatMessage();
        message.content = "[File uploaded to sandbox: /tmp/report.xlsx]";
        message.createdAt = start.plusMinutes(2).plusSeconds(1);

        store.carrySandboxFilesOver(KEY.sessionId(), "session-2", KEY.userId(), List.of(message));

        // the sandbox takes the latest record of each place
        assertEquals("uploads/version-2.xlsx", repository.findSandboxAttachments("session-2", KEY.userId()).stream()
                .max(Comparator.comparing(file -> file.createdAt)).orElseThrow().blobName);
    }

    @Test
    void refusesToReadAnotherUsersObject() {
        var ref = store.put(KEY, new byte[]{1}, "image/png", "photo.png", "attachment");

        assertTrue(store.read(new SessionMediaKey("session-1", "user-2"), ref).isEmpty());
    }

    @Test
    void treatsAnObjectPastTheTtlAsMissingAndDeletesIt() {
        var ref = store.put(KEY, new byte[]{1}, "image/png", "photo.png", "attachment");
        repository.media.getFirst().createdAt = ZonedDateTime.now().minusHours(25);

        assertTrue(store.read(KEY, ref).isEmpty());
        assertTrue(repository.media.isEmpty());
        assertTrue(storage.objects.isEmpty());
    }

    private static final class FakeResolver extends ObjectStorageServiceResolver {
        private final ObjectStorageService storage;

        FakeResolver(ObjectStorageService storage) {
            this.storage = storage;
        }

        @Override
        public ObjectStorageService resolve() {
            return storage;
        }

        @Override
        public String multimodalContainer() {
            return "multimodal";
        }
    }

    private static final class FakeStorage implements ObjectStorageService {
        private final Map<String, byte[]> objects = new LinkedHashMap<>();
        private boolean failing;

        @Override
        public UploadCredential generateUploadCredential(String container, String blobName) {
            return null;
        }

        @Override
        public DownloadCredential generateDownloadCredential(String container, String blobName) {
            return null;
        }

        @Override
        public byte[] downloadObject(String container, String blobName) {
            return objects.get(blobName);
        }

        @Override
        public void uploadObject(String container, String blobName, Path file) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void uploadObject(String container, String blobName, byte[] data, String contentType) {
            objects.put(blobName, data);
        }

        @Override
        public void downloadObjectToFile(String container, String blobName, Path target) {
            throw new UnsupportedOperationException();
        }

        @Override
        public ObjectMetadata headObject(String container, String blobName) {
            var data = objects.get(blobName);
            return data == null ? null : new ObjectMetadata((long) data.length, "etag-" + blobName, null, null);
        }

        @Override
        public boolean exists(String container, String blobName) {
            if (failing) throw new IllegalStateException("storage is unavailable");
            return objects.containsKey(blobName);
        }

        @Override
        public void deleteObject(String container, String blobName) {
            objects.remove(blobName);
        }

        @Override
        public void copyObject(String sourceContainer, String sourceBlobName, String targetContainer, String targetBlobName) {
            var data = objects.get(sourceBlobName);
            if (data == null) throw new IllegalStateException("no such object: " + sourceBlobName);
            objects.put(targetBlobName, data);
        }
    }

    private static final class FakeRepository implements SessionAttachmentRefRepository {
        private final List<SessionAttachmentRef> media = new ArrayList<>();

        @Override
        public void insert(SessionAttachmentRef reference) {
            media.add(reference);
        }

        @Override
        public boolean insertIfAbsent(SessionAttachmentRef reference) {
            return media.add(reference);
        }

        @Override
        public SessionAttachmentRef findOwned(String referenceId, String sessionId, String userId) {
            return media.stream()
                    .filter(reference -> reference.id.equals(referenceId)
                            && reference.sessionId.equals(sessionId)
                            && reference.userId.equals(userId))
                    .findFirst().orElse(null);
        }

        @Override
        public List<SessionAttachmentRef> findOwnedByPrefix(String prefix, String sessionId, String userId) {
            throw new UnsupportedOperationException();
        }

        @Override
        public List<SessionAttachmentRef> findOwnedVideos(String sessionId, String userId) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void attachFile(String referenceId, String fileId) {
            throw new UnsupportedOperationException();
        }

        @Override
        public List<SessionAttachmentRef> findAllBySource(String sessionId, String userId, String container, String blobName) {
            return media.stream()
                    .filter(reference -> reference.sessionId.equals(sessionId)
                            && reference.userId.equals(userId)
                            && reference.container.equals(container)
                            && reference.blobName.equals(blobName))
                    .toList();
        }

        @Override
        public List<SessionAttachmentRef> findSandboxAttachments(String sessionId, String userId) {
            return media.stream()
                    .filter(reference -> reference.sessionId.equals(sessionId) && reference.userId.equals(userId)
                            && SessionAttachmentRef.KIND_SANDBOX.equals(reference.kind))
                    // newest first, like the database
                    .sorted(Comparator.comparing((SessionAttachmentRef reference) -> reference.createdAt).reversed())
                    .toList();
        }

        @Override
        public List<SessionAttachmentRef> findOwnedMedia(String sessionId, String userId) {
            return media.stream()
                    .filter(reference -> reference.sessionId.equals(sessionId) && reference.userId.equals(userId))
                    .toList();
        }

        @Override
        public List<SessionAttachmentRef> findExpiredMedia(ZonedDateTime cutoff, int limit) {
            return media.stream()
                    .filter(reference -> reference.createdAt != null && reference.createdAt.isBefore(cutoff))
                    .limit(limit)
                    .toList();
        }

        @Override
        public void delete(String referenceId) {
            media.removeIf(reference -> reference.id.equals(referenceId));
        }
    }
}
