package ai.core.server.yearreview;

import java.time.Instant;
import java.time.LocalDate;
import java.time.Month;
import java.time.MonthDay;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.Optional;

/**
 * The calendar year of one review, read in the time zone of the person who opens it. A review can be opened a few days
 * before its year ends, on the same day the New Year theme starts, and then counts up to today.
 *
 * @author Xander
 */
public record YearReviewPeriod(int year, ZoneId zone, LocalDate through) {
    static final ZoneId DEFAULT_ZONE = ZoneId.of("Asia/Shanghai");
    // chats have been recorded since 2026
    private static final int FIRST_YEAR = 2026;
    private static final MonthDay OPENS_ON = MonthDay.of(Month.DECEMBER, 27);

    /** Empty when that year has no review, or not yet. */
    public static Optional<YearReviewPeriod> of(int year, String timeZone, Instant now) {
        var zone = zoneOf(timeZone);
        var today = now.atZone(zone).toLocalDate();
        if (year < FIRST_YEAR || year > today.getYear() || today.isBefore(OPENS_ON.atYear(year))) return Optional.empty();
        var lastDay = LocalDate.of(year, Month.DECEMBER, 31);
        return Optional.of(new YearReviewPeriod(year, zone, today.isBefore(lastDay) ? today : lastDay));
    }

    private static ZoneId zoneOf(String timeZone) {
        return timeZone != null && ZoneId.getAvailableZoneIds().contains(timeZone) ? ZoneId.of(timeZone) : DEFAULT_ZONE;
    }

    /** inclusive */
    public ZonedDateTime from() {
        return LocalDate.of(year, Month.JANUARY, 1).atStartOfDay(zone);
    }

    /** exclusive */
    public ZonedDateTime to() {
        return LocalDate.of(year + 1, Month.JANUARY, 1).atStartOfDay(zone);
    }
}
