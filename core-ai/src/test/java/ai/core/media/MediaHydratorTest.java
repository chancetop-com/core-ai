package ai.core.media;

import ai.core.llm.domain.CompletionRequest;
import ai.core.llm.domain.Content;
import ai.core.llm.domain.Message;
import ai.core.llm.domain.RoleType;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * @author core-ai
 */
class MediaHydratorTest {
    private static final SessionMediaKey KEY = new SessionMediaKey("session-1", "user-1");
    private static final MediaRef REF = MediaRef.file("sha-1", "C:/missing/photo.png", "image/png", "png", 3, "sha-1")
            .displayName("photo.png")
            .source("attachment");
    private static final byte[] PNG = {(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A};
    private static final byte[] JPEG = {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0};

    private static Content hydrated(byte[] bytes) {
        var request = CompletionRequest.of(List.of(Message.of(RoleType.USER, Content.of(REF))), null, null, "model", null);
        request.setMediaStore(new StubStore(bytes));
        request.setMediaKey(KEY);
        return MediaHydrator.hydrate(request).messages.getFirst().content.getFirst();
    }

    @Test
    void replacesARefWithTheWireDataUriAndLeavesTheInputUntouched() {
        var message = Message.of(RoleType.USER, Content.of(REF));
        var request = CompletionRequest.of(List.of(message), null, null, "model", null);
        request.setMediaStore(new StubStore(PNG));
        request.setMediaKey(KEY);

        var wire = MediaHydrator.hydrate(request);

        var part = wire.messages.getFirst().content.getFirst();
        assertEquals(Content.ContentType.IMAGE_URL, part.type);
        assertEquals("data:image/png;base64," + Base64.getEncoder().encodeToString(PNG), part.imageUrl.url);
        assertEquals(Content.ContentType.IMAGE_REF, message.content.getFirst().type);
    }

    @Test
    void degradesAMissingObjectToATextPlaceholder() {
        var part = hydrated(null);

        assertEquals(Content.ContentType.TEXT, part.type);
        assertTrue(part.text.contains("photo.png"));
    }

    @Test
    void namesTheFormatTheBytesReallyHave() {
        var part = hydrated(JPEG);

        assertEquals("image/jpeg", part.imageUrl.format);
        assertTrue(part.imageUrl.url.startsWith("data:image/jpeg;base64,"));
    }

    @Test
    void neverSendsAFileNoModelCanRead() {
        var part = hydrated("<svg xmlns='http://www.w3.org/2000/svg'/>".getBytes(StandardCharsets.UTF_8));

        assertEquals(Content.ContentType.TEXT, part.type);
        assertTrue(part.text.contains("photo.png"));
        assertTrue(part.text.contains("not a readable image"));
    }

    @Test
    void refusesToEncodeAnUnhydratedRef() {
        var messages = List.of(Message.of(RoleType.USER, Content.of(REF)));
        assertThrows(IllegalStateException.class, () -> MediaHydrator.assertNoUnhydratedRefs(messages));
    }

    private static final class StubStore implements SessionMediaStore {
        private final byte[] bytes;

        private StubStore(byte[] bytes) {
            this.bytes = bytes;
        }

        @Override
        public MediaRef put(SessionMediaKey key, byte[] bytes, String mediaType, String displayName, String source) {
            throw new UnsupportedOperationException();
        }

        @Override
        public MediaRef register(SessionMediaKey key, MediaRef existing) {
            return existing;
        }

        @Override
        public Optional<MediaRef> find(SessionMediaKey key, String mediaId) {
            return Optional.empty();
        }

        @Override
        public Optional<byte[]> read(SessionMediaKey key, MediaRef ref) {
            return Optional.ofNullable(bytes);
        }

        @Override
        public void deleteSession(String sessionId) {
        }

        @Override
        public MediaStoreStats stats() {
            return MediaStoreStats.EMPTY;
        }
    }
}
