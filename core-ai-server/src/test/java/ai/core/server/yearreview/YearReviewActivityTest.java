package ai.core.server.yearreview;

import ai.core.server.yearreview.YearReviewActivity.Day;
import ai.core.server.yearreview.YearReviewStatsStore.MessageSlot;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.Month;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class YearReviewActivityTest {
    private static final ZoneId SHANGHAI = ZoneId.of("Asia/Shanghai");
    private static final double DELTA = 0.0001;

    private static MessageSlot shanghai(String localTime, long messages) {
        return new MessageSlot(LocalDateTime.parse(localTime).atZone(SHANGHAI), messages);
    }

    private static YearReviewActivity activity(MessageSlot... slots) {
        return YearReviewActivity.of(List.of(slots), SHANGHAI);
    }

    @Test
    void readsDaysInTheTimeZoneOfThePerson() {
        var slots = List.of(new MessageSlot(ZonedDateTime.parse("2026-08-14T18:47:00Z"), 2), new MessageSlot(ZonedDateTime.parse("2026-08-15T01:00:00Z"), 1));

        assertEquals(List.of(new Day(LocalDate.of(2026, 8, 15), 3)), YearReviewActivity.of(slots, SHANGHAI).days());
        assertEquals(List.of(new Day(LocalDate.of(2026, 8, 14), 3)), YearReviewActivity.of(slots, ZoneId.of("America/Los_Angeles")).days());
    }

    @Test
    void addsUpMessagesOfADay() {
        var activity = activity(shanghai("2026-03-02T09:00:00", 4), shanghai("2026-03-02T17:30:00", 3), shanghai("2026-03-04T10:00:00", 1));

        assertEquals(List.of(new Day(LocalDate.of(2026, 3, 2), 7), new Day(LocalDate.of(2026, 3, 4), 1)), activity.days());
        assertEquals(8, activity.messages());
        assertEquals(new Day(LocalDate.of(2026, 3, 2), 7), activity.busiestDay());
    }

    @Test
    void equallyBusyDaysHaveNoBusiestOne() {
        assertNull(activity(shanghai("2026-03-02T09:00:00", 3), shanghai("2026-03-03T09:00:00", 3), shanghai("2026-03-04T10:00:00", 1)).busiestDay());
    }

    @Test
    void findsTheLongestRunOfDaysAcrossMonths() {
        var activity = activity(shanghai("2026-04-29T09:00:00", 1), shanghai("2026-04-30T09:00:00", 1), shanghai("2026-05-01T09:00:00", 1),
            shanghai("2026-05-03T09:00:00", 1), shanghai("2026-05-04T09:00:00", 1));

        assertEquals(3, activity.longestStreak());
    }

    @Test
    void aMessageAfterMidnightIsLaterThanOneBeforeIt() {
        var activity = activity(shanghai("2026-06-01T23:50:00", 1), shanghai("2026-08-14T02:47:00", 1), shanghai("2026-09-01T05:10:00", 1));

        assertEquals(LocalDateTime.parse("2026-08-14T02:47:00"), activity.latestNight());
    }

    @Test
    void daytimeWorkHasNoLatestNight() {
        assertNull(activity(shanghai("2026-06-01T21:59:00", 5), shanghai("2026-06-02T05:00:00", 5)).latestNight());
    }

    @Test
    void theBusiestMonthHasMostActiveDaysNotMostMessages() {
        var activity = activity(shanghai("2026-05-06T09:00:00", 90), shanghai("2026-10-08T09:00:00", 1), shanghai("2026-10-09T09:00:00", 1));

        assertEquals(Month.OCTOBER, activity.busiestMonth(1));
        assertNull(activity.busiestMonth(2));
        assertEquals(2, activity.activeMonths());
        assertFalse(activity.isMonthAfterMonth());
        assertTrue(activity(shanghai("2026-05-06T09:00:00", 1), shanghai("2026-06-08T09:00:00", 1), shanghai("2026-07-09T09:00:00", 1)).isMonthAfterMonth());
    }

    @Test
    void measuresTheRhythmOfTheYear() {
        var activity = activity(shanghai("2026-06-04T23:00:00", 1), shanghai("2026-06-05T01:30:00", 1), shanghai("2026-06-05T14:00:00", 1),
            shanghai("2026-06-06T06:30:00", 1), shanghai("2026-06-06T07:30:00", 1), shanghai("2026-06-08T14:00:00", 1));

        assertEquals(0.25, activity.nightShare(), DELTA, "one night that went on after midnight");
        assertEquals(0.25, activity.earlyShare(), DELTA);
        assertEquals(0.25, activity.weekendShare(), DELTA);
    }

    @Test
    void oneLongSaturdayDoesNotMakeAWeekendPerson() {
        var activity = activity(shanghai("2026-06-01T09:00:00", 5), shanghai("2026-06-02T09:00:00", 5), shanghai("2026-06-03T09:00:00", 5),
            shanghai("2026-06-04T09:00:00", 5), shanghai("2026-06-06T14:00:00", 200));

        assertEquals(0.2, activity.weekendShare(), DELTA);
    }

    @Test
    void copesWithNoActivity() {
        var activity = activity();

        assertTrue(activity.isEmpty());
        assertEquals(0, activity.longestStreak());
        assertNull(activity.busiestDay());
        assertNull(activity.busiestMonth(0));
        assertNull(activity.latestNight());
        assertEquals(0, activity.nightShare(), DELTA);
    }
}
