package ai.core.server.yearreview;

import ai.core.server.yearreview.YearReviewStatsStore.ConversationTitle;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Optional;
import java.util.Queue;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class YearReviewLetterServiceTest {
    private static final String USER = "user-1";
    private static final YearReviewStats BY_DAY = year(20, LocalTime.NOON);
    private static final YearReviewStats BY_NIGHT = year(20, LocalTime.of(23, 0));
    private static final YearReviewStats HARDLY_ANYTHING = year(2, LocalTime.NOON);

    private static YearReviewStats year(int days, LocalTime time) {
        return YearReviewFixtures.stats(YearReviewFixtures.activity(LocalDate.of(2026, 4, 20), days, 7, time), YearReviewFixtures.NOTHING_MADE);
    }

    private static YearReviewLetter written(String sentence) {
        var letter = YearReviewFixtures.letter();
        letter.language = "zh";
        letter.zh.sentence = sentence;
        return letter;
    }

    private final InMemoryLetterStore letters = new InMemoryLetterStore();
    private final Queue<Runnable> waitingTasks = new ArrayDeque<>();
    private final YearReviewLetterService service = new YearReviewLetterService();

    @BeforeEach
    void setUp() {
        service.letterStore = letters;
        service.statsStore = mock(YearReviewStatsStore.class);
        service.writer = mock(YearReviewLetterWriter.class);
        service.background = waitingTasks::add;
        when(service.statsStore.conversationTitles(anyString(), any(), any(), anyInt())).thenReturn(List.of(new ConversationTitle("chat-1", "写一份周报")));
        when(service.statsStore.allStillThere(anyList())).thenReturn(Boolean.TRUE);
        when(service.writer.write(anyString(), any(), any())).thenReturn(written("第一封信。"), written("第二封信。"));
    }

    @Test
    void showsAReadyMadeLetterUntilThePersonalOneIsWritten() {
        var first = service.letter(USER, BY_DAY);

        assertTrue(first.pending());
        assertEquals("zh", first.letter().language);
        assertNull(first.letter().origin);
        assertTrue(service.progress(USER, 2026).pending());
        assertNull(service.progress(USER, 2026).letter());

        waitingTasks.remove().run();

        assertEquals("第一封信。", service.progress(USER, 2026).letter().zh.sentence);
        assertPersonal("第一封信。", service.letter(USER, BY_DAY));
        assertTrue(waitingTasks.isEmpty());
    }

    @Test
    void openingThePageTwiceStartsOneWriter() {
        assertTrue(service.letter(USER, BY_DAY).pending());
        assertTrue(service.letter(USER, BY_DAY).pending());

        assertEquals(1, waitingTasks.size());
    }

    @Test
    void keepsTheReadyMadeLetterWhenTheModelFails() {
        when(service.writer.write(anyString(), any(), any())).thenThrow(new IllegalStateException("upstream said: 写一份周报"));
        service.letter(USER, BY_DAY);

        waitingTasks.remove().run();

        assertEquals("IllegalStateException", letters.error);
        assertFalse(service.progress(USER, 2026).pending());
        assertNull(service.progress(USER, 2026).letter());
    }

    @Test
    void theOldLetterStaysUntilTheNewOneIsThere() {
        writeFirstLetter();

        assertPersonal("第一封信。", service.letter(USER, BY_NIGHT));
        assertPersonal("第一封信。", service.progress(USER, 2026));
        waitingTasks.remove().run();

        assertPersonal("第二封信。", service.letter(USER, BY_NIGHT));
        verify(service.writer, times(2)).write(anyString(), any(), any());
    }

    @Test
    void keepsTheOldLetterWhenItIsTooEarlyToWriteAgain() {
        writeFirstLetter();
        letters.tooEarly = true;

        assertPersonal("第一封信。", service.letter(USER, BY_NIGHT));

        assertTrue(waitingTasks.isEmpty());
    }

    @Test
    void showsALetterThatWasFinishedWhileThePageWasLooking() {
        letters.finishedByAnotherReplica = written("别的副本写好的信。");

        assertPersonal("别的副本写好的信。", service.letter(USER, BY_DAY));
        assertTrue(waitingTasks.isEmpty());
    }

    @Test
    void forgetsALetterWrittenFromADeletedChat() {
        writeFirstLetter();
        when(service.statsStore.allStillThere(List.of("chat-1"))).thenReturn(Boolean.FALSE);

        assertNull(service.progress(USER, 2026).letter());
        assertTrue(letters.get(USER, 2026).isEmpty());
        var current = service.letter(USER, BY_DAY);

        assertTrue(current.pending());
        assertNull(current.letter().origin);
        assertEquals(1, waitingTasks.size());
    }

    @Test
    void doesNotKeepALetterWhoseChatWasDeletedMeanwhile() {
        service.letter(USER, BY_DAY);
        when(service.statsStore.allStillThere(List.of("chat-1"))).thenReturn(Boolean.FALSE);

        waitingTasks.remove().run();

        assertEquals("a chat was deleted in the meantime", letters.error);
        assertNull(letters.get(USER, 2026).orElseThrow().letter());
    }

    @Test
    void asksNoModelWhenTheTurnCameTooLate() {
        service.letter(USER, BY_DAY);
        letters.discard(USER, 2026, letters.get(USER, 2026).orElseThrow().claimToken());

        waitingTasks.remove().run();

        verify(service.writer, never()).write(anyString(), any(), any());
    }

    @Test
    void asksNoModelAboutAYearWithHardlyAnyMessagesAndKeepsNoLetterOfIt() {
        var current = service.letter(USER, HARDLY_ANYTHING);

        assertFalse(current.pending());
        assertNull(current.letter().language);
        verifyNoInteractions(service.writer);

        writeFirstLetter();
        assertNotEquals("第一封信。", service.letter(USER, HARDLY_ANYTHING).letter().zh.sentence);
        assertTrue(letters.get(USER, 2026).isEmpty());
    }

    private void writeFirstLetter() {
        service.letter(USER, BY_DAY);
        waitingTasks.remove().run();
    }

    private void assertPersonal(String sentence, YearReviewLetterService.CurrentLetter current) {
        assertEquals(sentence, current.letter().zh.sentence);
        assertFalse(current.pending());
    }

    /** One row, with the same rules about who may write as the real store, except that time does not matter. */
    private static final class InMemoryLetterStore implements YearReviewLetterStore {
        String error;
        boolean tooEarly;
        YearReviewLetter finishedByAnotherReplica;
        private String token;
        private boolean writing;
        private YearReviewLetter letter;

        @Override
        public Optional<StoredLetter> get(String userId, int year) {
            return token == null ? Optional.empty() : Optional.of(new StoredLetter(token, writing, letter));
        }

        @Override
        public boolean claim(String userId, int year, Claim claim) {
            if (finishedByAnotherReplica != null) {
                token = "another replica";
                letter = finishedByAnotherReplica;
                letter.origin = new YearReviewLetter.Origin();
                letter.origin.conversations = List.of();
                return false;
            }
            if (writing || tooEarly) return false;
            token = claim.token();
            writing = true;
            return true;
        }

        @Override
        public boolean renew(String userId, int year, String claimToken) {
            return writing && claimToken.equals(token);
        }

        @Override
        public boolean complete(String userId, int year, String claimToken, YearReviewLetter written) {
            if (!renew(userId, year, claimToken)) return false;
            writing = false;
            letter = written;
            return true;
        }

        @Override
        public void fail(String userId, int year, String claimToken, String message) {
            writing = false;
            error = message;
        }

        @Override
        public void discard(String userId, int year, String claimToken) {
            if (!claimToken.equals(token)) return;
            token = null;
            writing = false;
            letter = null;
        }
    }
}
