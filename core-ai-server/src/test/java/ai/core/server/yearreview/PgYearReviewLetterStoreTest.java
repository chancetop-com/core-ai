package ai.core.server.yearreview;

import ai.core.server.yearreview.YearReviewLetter.Origin;
import ai.core.server.yearreview.YearReviewLetter.Text;
import ai.core.server.yearreview.YearReviewLetterStore.Claim;
import core.framework.internal.db.DatabaseImpl;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

@EnabledIfEnvironmentVariable(named = "CORE_AI_PG_TEST_URL", matches = ".+")
class PgYearReviewLetterStoreTest {
    private static final DatabaseImpl DATABASE = YearReviewTestDatabase.open(PgYearReviewLetterRow.class);

    private static YearReviewLetter letter(String sentence) {
        var letter = new YearReviewLetter();
        letter.language = "zh";
        letter.zh = Text.of(sentence, "愿新的一年一切顺利。");
        letter.en = Text.of("You kept asking.", "May it go well.");
        letter.origin = new Origin();
        letter.origin.promptVersion = 1;
        letter.origin.basis = "facts";
        letter.origin.conversations = List.of("chat-1");
        return letter;
    }

    @AfterAll
    static void closeDatabase() {
        DATABASE.close();
    }

    private final PgYearReviewLetterStore store = new PgYearReviewLetterStore();
    private String user;

    @BeforeEach
    void setUp() {
        store.database = DATABASE;
        user = "user-" + UUID.randomUUID();
    }

    @Test
    void writesOnceAndKeepsTheLetter() {
        assertTrue(claim("first", 1, "facts"));
        assertTrue(store.get(user, 2026).orElseThrow().writing());
        assertFalse(claim("second", 1, "facts"));

        assertTrue(store.complete(user, 2026, "first", letter("你常在夜里\0提问。")));

        var stored = store.get(user, 2026).orElseThrow();
        assertFalse(stored.writing());
        assertEquals("你常在夜里提问。", stored.letter().zh.sentence);
        assertEquals("facts", stored.letter().origin.basis);
        assertEquals(List.of("chat-1"), stored.letter().origin.conversations);
        assertFalse(claim("third", 1, "facts"));
        assertTrue(store.get(user, 2027).isEmpty());
    }

    @Test
    void onlyOneOfManyReplicasWins() throws Exception {
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var claims = java.util.stream.IntStream.range(0, 24).<Callable<Boolean>>mapToObj(i -> () -> claim("replica-" + i, 1, "facts")).toList();
            int winners = 0;
            for (var result : executor.invokeAll(claims)) if (result.get()) winners++;
            assertEquals(1, winners);
        }
    }

    @Test
    void writesAgainADayLaterWhenTheFactsChange() {
        claim("first", 1, "facts");
        assertFalse(claim("second", 1, "other facts"), "a letter in progress is left alone");
        store.complete(user, 2026, "first", letter("旧的寄语在这里。"));
        assertFalse(claim("second", 1, "other facts"), "not over and over on the same day");

        moveClaimBack("25 hours");
        assertFalse(claim("second", 1, "facts"));
        assertTrue(claim("second", 1, "other facts"));

        var stored = store.get(user, 2026).orElseThrow();
        assertTrue(stored.writing());
        assertEquals("旧的寄语在这里。", stored.letter().zh.sentence, "readable until the new one is there");
        assertFalse(store.renew(user, 2026, "first"));
        assertFalse(store.complete(user, 2026, "first", letter("迟到的寄语在这里。")), "a lost claim must not overwrite the new one");
        assertTrue(store.complete(user, 2026, "second", letter("新的寄语在这里。")));
        assertEquals("新的寄语在这里。", store.get(user, 2026).orElseThrow().letter().zh.sentence);
    }

    @Test
    void anOlderReleaseNeverReplacesANewerLetter() {
        claim("new", 2, "facts");
        store.complete(user, 2026, "new", letter("新版本写的寄语。"));

        assertFalse(claim("old", 1, "facts"));
        moveClaimBack("25 hours");
        assertFalse(claim("old", 1, "other facts"));
        assertTrue(claim("newer", 3, "facts"));
    }

    @Test
    void stopsAfterAFewFailuresAndTriesAgainLater() {
        for (int attempt = 1; attempt <= PgYearReviewLetterStore.MAX_ATTEMPTS; attempt++) {
            assertTrue(claim("attempt-" + attempt, 1, "facts"));
            store.fail(user, 2026, "attempt-" + attempt, "SomeException");
        }
        assertFalse(claim("one-too-many", 1, "facts"));
        assertFalse(claim("one-too-many", 1, "other facts"), "looking from another time zone gives no new attempts");
        assertFalse(store.get(user, 2026).orElseThrow().writing());

        moveClaimBack("2 hours");
        assertTrue(claim("later", 1, "facts"));
    }

    @Test
    void takesOverAnAbandonedLetter() {
        claim("crashed", 1, "facts");
        moveClaimBack("11 minutes");

        assertFalse(store.get(user, 2026).orElseThrow().writing());
        assertTrue(claim("successor", 1, "facts"));
        store.fail(user, 2026, "crashed", "too late");
        assertTrue(store.get(user, 2026).orElseThrow().writing());
    }

    @Test
    void aLetterThatWaitedLongForItsTurnIsNotTakenOver() {
        claim("patient", 1, "facts");
        moveClaimBack("9 minutes");
        assertTrue(store.renew(user, 2026, "patient"));
        moveClaimBack("9 minutes");

        assertFalse(claim("successor", 1, "facts"));
    }

    @Test
    void discardsOnlyTheLetterItWasAskedTo() {
        claim("first", 1, "facts");
        store.complete(user, 2026, "first", letter("要被忘掉的寄语。"));

        store.discard(user, 2026, "someone-else");
        assertTrue(store.get(user, 2026).isPresent());
        store.discard(user, 2026, "first");
        assertTrue(store.get(user, 2026).isEmpty());
    }

    private boolean claim(String token, int promptVersion, String basis) {
        return store.claim(user, 2026, new Claim(token, promptVersion, basis));
    }

    private void moveClaimBack(String interval) {
        YearReviewTestDatabase.execute("UPDATE app.year_review_letters SET claimed_at = claimed_at - interval '" + interval + "' WHERE user_id = '" + user + "'");
    }
}
