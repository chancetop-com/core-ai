package ai.core.server.yearreview;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class YearReviewPeriodTest {
    @Test
    void countsUpToTodayWhileTheYearIsRunning() {
        var period = YearReviewPeriod.of(2026, "Asia/Shanghai", Instant.parse("2026-12-29T16:30:00Z")).orElseThrow();

        assertEquals(LocalDate.of(2026, 12, 30), period.through());
        assertEquals(Instant.parse("2025-12-31T16:00:00Z"), period.from().toInstant());
        assertEquals(Instant.parse("2026-12-31T16:00:00Z"), period.to().toInstant());
    }

    @Test
    void stopsAtNewYearsEveOnceTheYearIsOver() {
        var period = YearReviewPeriod.of(2026, "America/New_York", Instant.parse("2027-02-10T00:00:00Z")).orElseThrow();

        assertEquals(LocalDate.of(2026, 12, 31), period.through());
    }

    @Test
    void endsWhenTheYearEndsWhereThePersonIs() {
        var midnightInShanghai = Instant.parse("2026-12-31T16:00:00Z");

        assertEquals(LocalDate.of(2026, 12, 31), YearReviewPeriod.of(2026, "Asia/Shanghai", midnightInShanghai).orElseThrow().through());
        assertEquals(LocalDate.of(2026, 12, 31), YearReviewPeriod.of(2026, "America/Los_Angeles", midnightInShanghai).orElseThrow().through());
        assertTrue(YearReviewPeriod.of(2027, "Asia/Shanghai", midnightInShanghai).isEmpty());
    }

    @Test
    void opensWithTheNewYearTheme() {
        assertTrue(YearReviewPeriod.of(2026, "UTC", Instant.parse("2026-12-26T23:59:59Z")).isEmpty());
        assertTrue(YearReviewPeriod.of(2026, "UTC", Instant.parse("2026-12-27T00:00:00Z")).isPresent());
        assertTrue(YearReviewPeriod.of(2025, "UTC", Instant.parse("2026-12-29T00:00:00Z")).isEmpty());
    }

    @Test
    void fallsBackToTheDefaultZone() {
        var now = Instant.parse("2026-12-29T00:00:00Z");

        assertEquals(YearReviewPeriod.DEFAULT_ZONE, YearReviewPeriod.of(2026, null, now).orElseThrow().zone());
        assertEquals(YearReviewPeriod.DEFAULT_ZONE, YearReviewPeriod.of(2026, "Mars/Olympus", now).orElseThrow().zone());
        assertEquals(ZoneId.of("Asia/Kathmandu"), YearReviewPeriod.of(2026, "Asia/Kathmandu", now).orElseThrow().zone());
    }
}
