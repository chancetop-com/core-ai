package ai.core.server.yearreview;

import ai.core.llm.domain.Message;
import ai.core.llm.domain.RoleType;
import ai.core.llm.providers.LLMStreamException;
import ai.core.utils.JsonUtil;
import core.framework.web.exception.BadRequestException;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Queue;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class YearReviewLetterWriterTest {
    private static final String USER = "li.wei@example.com";
    private static final YearReviewStats STATS = YearReviewFixtures.stats(YearReviewFixtures.activity(LocalDate.of(2026, 5, 4), 20, 7, LocalTime.of(23, 0)), YearReviewFixtures.NOTHING_MADE);
    private static final YearReviewTopics TOPICS = new YearReviewTopics(List.of("chat-1", "chat-2"), List.of("menu ideas for autumn"), "en");

    private static String good() {
        return JsonUtil.toJson(YearReviewFixtures.letter());
    }

    private static String withACount() {
        var letter = YearReviewFixtures.letter();
        letter.en.sentence = "You asked 312 questions in 2026.";
        return JsonUtil.toJson(letter);
    }

    private static YearReviewLetter write(YearReviewLetterWriter writer) {
        return writer.write(USER, STATS, TOPICS);
    }

    @Test
    void sendsWordsAboutTheYearAndNothingAboutThePerson() {
        var writer = new ScriptedWriter(good());

        var letter = write(writer);

        assertEquals("en", letter.language);
        var messages = writer.requests.getFirst();
        assertEquals(List.of(RoleType.SYSTEM, RoleType.USER), messages.stream().map(message -> message.role).toList());
        assertTrue(messages.getFirst().getTextContent().contains("during 2026"));
        assertFalse(messages.getFirst().getTextContent().contains("{next}"));
        var data = JsonUtil.toMap(messages.getLast().getTextContent());
        assertEquals(List.of("start_from", "when_they_came", "how_often", "topics"), List.copyOf(data.keySet()));
        assertEquals(List.of("menu ideas for autumn"), data.get("topics"));
        assertFalse(messages.toString().contains("li.wei"));
    }

    @Test
    void lettersToDifferentPeopleOpenDifferently() {
        var openings = new HashSet<Object>();
        for (int i = 0; i < 60; i++) {
            var writer = new ScriptedWriter(good());
            writer.write("user-" + i, STATS, TOPICS);
            openings.add(JsonUtil.toMap(writer.requests.getFirst().getLast().getTextContent()).get("start_from"));
        }
        assertEquals(5, openings.size());
    }

    @Test
    void readsAnAnswerWrappedInReasoningAndMarkdown() {
        var writer = new ScriptedWriter("<think>{maybe} I should ...</think>\n```json\n" + good() + "\n```");

        assertEquals(YearReviewFixtures.letter().zh.sentence, write(writer).zh.sentence);
    }

    @Test
    void letsTheModelCorrectItselfOnce() {
        for (var firstAnswer : List.of(withACount(), "{\"zh\":{\"sentence\":\"你说\"好\"\"}}", "I cannot help with that.", "")) {
            var writer = new ScriptedWriter(firstAnswer, good());

            assertEquals(YearReviewFixtures.letter().en.sentence, write(writer).en.sentence);

            assertEquals(2, writer.requests.size());
            assertTrue(writer.requests.getLast().getLast().getTextContent().startsWith("Not usable yet: "));
        }
    }

    @Test
    void givesUpAfterASecondBadAnswer() {
        var error = assertThrows(YearReviewLetterException.class, () -> write(new ScriptedWriter(withACount(), withACount())));

        assertFalse(error.getMessage().contains("312"), "the message must not quote the text");
    }

    @Test
    void rejectsAnythingThatIsNotALetter() {
        for (var output : List.of("", "null", "I cannot help with that.", "{\"zh\":", "{}")) {
            assertThrows(YearReviewLetterException.class, () -> write(new ScriptedWriter(output, output)));
        }
        assertThrows(YearReviewLetterException.class, () -> YearReviewLetterWriter.parse(null));
    }

    @Test
    void namesTheModelAndTheKindOfFailureButNothingThatWasSaid() {
        var refused = new LLMStreamException("LLM request rejected, statusCode=400, body={\"error\":\"menu ideas for autumn\"}");
        var switchedOff = new BadRequestException("gateway model is disabled: small");

        assertEquals("model=small, error=LLMStreamException, statusCode=400", YearReviewLetterWriter.describe("small", refused));
        assertEquals("model=small, error=BadRequestException, reason=gateway model is disabled: small", YearReviewLetterWriter.describe("small", switchedOff));
        assertEquals("model=small, error=IllegalStateException", YearReviewLetterWriter.describe("small", new IllegalStateException()));
    }

    private static final class ScriptedWriter extends YearReviewLetterWriter {
        final List<List<Message>> requests = new ArrayList<>();
        private final Queue<String> outputs;

        ScriptedWriter(String... outputs) {
            this.outputs = new ArrayDeque<>(List.of(outputs));
        }

        @Override
        protected String complete(List<Message> messages) {
            requests.add(List.copyOf(messages));
            return outputs.remove();
        }
    }
}
