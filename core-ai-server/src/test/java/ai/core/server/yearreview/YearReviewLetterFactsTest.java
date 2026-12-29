package ai.core.server.yearreview;

import ai.core.server.yearreview.YearReviewStats.Creations;
import ai.core.server.yearreview.YearReviewStatsStore.MessageSlot;
import ai.core.utils.JsonUtil;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

class YearReviewLetterFactsTest {
    private static final LocalDate MAY = LocalDate.of(2026, 5, 4);

    private static YearReviewLetterFacts facts(int days, int everyDays, LocalTime time) {
        return YearReviewLetterFacts.of(YearReviewFixtures.stats(YearReviewFixtures.activity(MAY, days, everyDays, time), YearReviewFixtures.NOTHING_MADE));
    }

    @Test
    void describesTheYearWithoutANumberOrAName() {
        var stats = YearReviewFixtures.stats(YearReviewFixtures.activity(MAY, 20, 1, LocalTime.of(23, 0)), new Creations(12, 0, 1));

        var facts = YearReviewLetterFacts.of(stats);

        assertEquals(List.of("often late in the evening or at night", "often at weekends"), facts.values().get("when_they_came"));
        assertEquals("on a number of days", facts.values().get("how_often"));
        assertEquals("May", facts.values().get("busiest_month"));
        assertEquals(List.of("images", "AI agents of their own"), facts.values().get("made"));
        assertFalse(JsonUtil.toJson(facts.values()).matches(".*(\\d|Menu writer).*"), "agents have names that other people chose");
    }

    @Test
    void ordinaryHoursAreNotWorthMentioning() {
        assertFalse(facts(20, 7, LocalTime.of(20, 0)).values().containsKey("when_they_came"));
    }

    @Test
    void onlyAnUnbrokenRowOfMonthsIsMonthAfterMonth() {
        assertEquals("only on a few days so far", facts(4, 1, LocalTime.NOON).values().get("how_often"));
        assertEquals("very often within a few months", facts(30, 1, LocalTime.NOON).values().get("how_often"));
        assertEquals("regularly, month after month", facts(30, 7, LocalTime.NOON).values().get("how_often"));

        var spring = YearReviewFixtures.activity(LocalDate.of(2026, 1, 1), 100, 1, LocalTime.NOON);
        assertEquals(4, spring.activeMonths());
        var slots = new ArrayList<>(spring.days().stream().filter(day -> day.date().getMonthValue() != 3)
            .map(day -> new MessageSlot(day.date().atTime(LocalTime.NOON).atZone(YearReviewFixtures.SHANGHAI), 1)).toList());
        slots.add(new MessageSlot(LocalDate.of(2026, 12, 1).atTime(LocalTime.NOON).atZone(YearReviewFixtures.SHANGHAI), 1));
        var withGaps = YearReviewFixtures.stats(YearReviewActivity.of(slots, YearReviewFixtures.SHANGHAI), YearReviewFixtures.NOTHING_MADE);
        assertEquals("again and again over the year", YearReviewLetterFacts.of(withGaps).values().get("how_often"));
    }

    @Test
    void oneMoreChatDoesNotChangeTheBasis() {
        var before = YearReviewFixtures.stats(YearReviewFixtures.activity(MAY, 40, 2, LocalTime.NOON), YearReviewFixtures.NOTHING_MADE);
        var after = YearReviewFixtures.stats(YearReviewFixtures.activity(MAY, 41, 2, LocalTime.NOON), YearReviewFixtures.NOTHING_MADE);

        assertEquals(YearReviewLetterFacts.of(before).basis(), YearReviewLetterFacts.of(after).basis());
    }

    @Test
    void aDifferentYearChangesTheBasis() {
        var byDay = YearReviewFixtures.stats(YearReviewFixtures.activity(MAY, 40, 2, LocalTime.NOON), YearReviewFixtures.NOTHING_MADE);
        var byNight = YearReviewFixtures.stats(YearReviewFixtures.activity(MAY, 40, 2, LocalTime.of(23, 0)), YearReviewFixtures.NOTHING_MADE);

        assertNotEquals(YearReviewLetterFacts.of(byDay).basis(), YearReviewLetterFacts.of(byNight).basis());
    }
}
