package ai.core.server.yearreview;

import ai.core.server.yearreview.YearReviewStats.Creations;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.HashSet;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class YearReviewReadyMadeLettersTest {
    @Test
    void recognisesEveryKindOfYear() {
        var examples = YearReviewFixtures.oneOfEach();
        assertEquals(YearReviewTrait.values().length, examples.size());
        examples.forEach((trait, stats) -> assertEquals(trait, YearReviewTrait.of(stats)));
    }

    @Test
    void aFewPicturesAmongManyMessagesDoNotMakeAMaker() {
        var stats = YearReviewFixtures.stats(YearReviewFixtures.activity(LocalDate.of(2026, 1, 5), 200, 1, LocalTime.NOON), new Creations(12, 3, 0));

        assertNotEquals(YearReviewTrait.MAKER, YearReviewTrait.of(stats));
    }

    @Test
    void everyLetterKeepsToTheRulesForWrittenOnes() {
        for (var stats : YearReviewFixtures.oneOfEach().values()) {
            for (int i = 0; i < 60; i++) {
                assertEquals(List.of(), YearReviewLetterRules.violations(YearReviewReadyMadeLetters.pick("user-" + i, stats, "zh"), 2026, List.of()));
            }
        }
    }

    @Test
    void staysTheSameForOnePersonAndDiffersBetweenPeople() {
        var stats = YearReviewFixtures.oneOfEach().get(YearReviewTrait.NIGHT);
        var first = YearReviewReadyMadeLetters.pick("user-1", stats, "zh");
        var again = YearReviewReadyMadeLetters.pick("user-1", stats, "zh");
        assertEquals(first.zh.sentence + first.zh.wish, again.zh.sentence + again.zh.wish);

        var letters = new HashSet<String>();
        for (int i = 0; i < 60; i++) {
            var letter = YearReviewReadyMadeLetters.pick("user-" + i, stats, "zh");
            letters.add(letter.zh.sentence + letter.zh.wish);
        }
        assertTrue(letters.size() >= 10, "only " + letters.size() + " different letters");
    }

    @Test
    void wishesForTheYearThatFollows() {
        var letter = YearReviewReadyMadeLetters.pick("user-1", YearReviewFixtures.oneOfEach().get(YearReviewTrait.EMPTY), null);

        assertTrue(letter.zh.wish.contains("2027"));
        assertTrue(letter.en.wish.contains("2027"));
    }
}
