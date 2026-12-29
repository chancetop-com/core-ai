package ai.core.server.yearreview;

import org.junit.jupiter.api.Test;

import java.util.HashSet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class YearReviewBlessingsTest {
    @Test
    void everyKindOfYearHasSeveralBlessingsOfFourCharacters() {
        for (var year : YearReviewFixtures.oneOfEach().entrySet()) {
            var blessings = new HashSet<String>();
            for (int i = 0; i < 60; i++) {
                var blessing = YearReviewBlessings.pick("user-" + i, year.getValue());
                assertTrue(blessing.characters().matches("\\p{IsHan}{4}"), blessing.characters());
                assertFalse(blessing.meaning().isBlank(), blessing.characters());
                blessings.add(blessing.characters());
            }
            assertEquals(4, blessings.size(), year.getKey() + " has " + blessings);
        }
    }

    @Test
    void staysTheSameForOnePerson() {
        var stats = YearReviewFixtures.oneOfEach().get(YearReviewTrait.NIGHT);

        assertEquals(YearReviewBlessings.pick("user-1", stats), YearReviewBlessings.pick("user-1", stats));
    }
}
