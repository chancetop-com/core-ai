package ai.core.server.session.fork;

import ai.core.server.domain.ChatMessage;
import ai.core.server.session.context.SessionContextViewRecord;
import ai.core.server.session.context.SessionLlmMessageRecord;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * @author Xander
 */
class SessionForkMediaHelperTest {
    private static SessionLlmMessageRecord modelMessage(long seq, String payload) {
        var message = new SessionLlmMessageRecord();
        message.seq = seq;
        message.payloadJson = payload;
        return message;
    }

    private static SessionContextViewRecord view(long afterSeq, String messages) {
        var view = new SessionContextViewRecord();
        view.afterLlmSeq = afterSeq;
        view.syntheticMessagesJson = messages;
        return view;
    }

    @Test
    void findsUploadedPicturesNextToStoredMedia() {
        var message = new ChatMessage();
        message.content = "{\"image_ref\":{\"id\":\"image_66fd2f2e-2700-45b4-8c46-74c648e9c7d2\"},"
                + "\"image_url\":\"/api/sessions/s-1/media/media_1\",\"reference\":\"video_2\"}";

        var ids = SessionForkMediaHelper.extractRefIds(List.of(message), null, null, null, null);

        assertEquals(Set.of("image_66fd2f2e-2700-45b4-8c46-74c648e9c7d2", "media_1", "video_2"), ids);
    }

    @Test
    void leavesOutWhatWasSaidAfterTheForkPoint() {
        var messages = List.of(modelMessage(1, "media_1"), modelMessage(4, "media_4"));
        var views = List.of(view(2, "media_2"), view(5, "media_5"));

        assertEquals(Set.of("media_1", "media_2"), SessionForkMediaHelper.extractRefIds(null, messages, views, 3L, null));
    }
}
