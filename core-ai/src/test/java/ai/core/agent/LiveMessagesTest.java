package ai.core.agent;

import ai.core.llm.domain.Message;
import ai.core.llm.domain.RoleType;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CyclicBarrier;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * @author xander
 */
class LiveMessagesTest {
    private static Message user(String text) {
        return Message.of(RoleType.USER, text);
    }

    private static List<String> texts(List<Message> messages) {
        return messages.stream().map(Message::getTextContent).toList();
    }

    private static void await(CyclicBarrier barrier) {
        try {
            barrier.await();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    void aMessageAddedMeanwhileStaysBehindTheReplacement() {
        var messages = LiveMessages.create();
        messages.addAll(List.of(user("a"), user("b"), user("c")));
        int before = messages.size();
        LiveMessages.add(messages, user("stopped"));

        LiveMessages.replaceFirst(messages, before, List.of(user("summary")));

        assertEquals(List.of("summary", "stopped"), texts(messages));
    }

    @Test
    void replacesInAPlainList() {
        var messages = new ArrayList<>(List.of(user("a"), user("b")));

        LiveMessages.replaceFirst(messages, 2, List.of(user("summary")));

        assertEquals(List.of("summary"), texts(messages));
    }

    @Test
    void acceptsAReplacementThatIsAViewOfTheListItself() {
        var messages = LiveMessages.create();
        messages.addAll(List.of(user("a"), user("b"), user("c")));

        LiveMessages.replaceFirst(messages, 3, messages.subList(1, 3));

        assertEquals(List.of("b", "c"), texts(messages));
    }

    @Test
    void neitherLosesAMessageNorShowsAHalfDoneReplacement() throws Exception {
        for (int round = 0; round < 300; round++) {
            var messages = LiveMessages.create();
            var base = IntStream.range(0, 20).mapToObj(i -> user("m" + i)).toList();
            messages.addAll(base);
            var start = new CyclicBarrier(3);
            var replacing = CompletableFuture.runAsync(() -> {
                await(start);
                for (int i = 0; i < 20; i++) LiveMessages.replaceFirst(messages, base.size(), base);
            });
            var stopping = CompletableFuture.runAsync(() -> {
                await(start);
                LiveMessages.add(messages, user("stopped"));
            });
            await(start);
            for (int i = 0; i < 20; i++) {
                var saved = texts(LiveMessages.snapshot(messages));
                assertEquals(texts(base), saved.subList(0, base.size()), "a save must see the whole conversation");
            }
            CompletableFuture.allOf(replacing, stopping).get();

            assertEquals(base.size() + 1, messages.size());
            assertEquals("stopped", messages.getLast().getTextContent());
        }
    }
}
