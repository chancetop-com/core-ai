package ai.core.server.yearreview;

import ai.core.server.yearreview.YearReviewStatsStore.MessageSlot;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.Month;
import java.time.ZoneId;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * When a person wrote during the year, read in that person's own time zone.
 *
 * @author Xander
 */
public final class YearReviewActivity {
    private static final int SECONDS_PER_DAY = 86_400;
    private static final LocalTime MORNING_STARTS = LocalTime.of(5, 0);
    private static final LocalTime EARLY_ENDS = LocalTime.of(8, 0);
    private static final LocalTime NIGHT_STARTS = LocalTime.of(22, 0);

    public static YearReviewActivity of(List<MessageSlot> slots, ZoneId zone) {
        var activity = new YearReviewActivity();
        var messagesByDay = new TreeMap<LocalDate, Long>();
        for (var slot : slots) {
            var local = slot.lastAt().withZoneSameInstant(zone).toLocalDateTime();
            messagesByDay.merge(local.toLocalDate(), slot.messages(), Long::sum);
            activity.add(local, slot.messages());
        }
        activity.days = messagesByDay.entrySet().stream().map(entry -> new Day(entry.getKey(), entry.getValue())).toList();
        return activity;
    }

    private static boolean isNight(LocalTime time) {
        return !time.isBefore(NIGHT_STARTS) || time.isBefore(MORNING_STARTS);
    }

    private static boolean isWeekend(LocalDate date) {
        return date.getDayOfWeek() == DayOfWeek.SATURDAY || date.getDayOfWeek() == DayOfWeek.SUNDAY;
    }

    /** Counts from the morning on, so 02:47 is later in a night than 23:50. */
    private static int secondsIntoDay(LocalTime time) {
        return Math.floorMod(time.toSecondOfDay() - MORNING_STARTS.toSecondOfDay(), SECONDS_PER_DAY);
    }

    // days, not messages: one long Saturday does not make somebody a weekend person
    private final Set<LocalDate> nights = new HashSet<>();
    private final Set<LocalDate> earlyMornings = new HashSet<>();
    private final Set<LocalDate> weekendDays = new HashSet<>();
    private List<Day> days = List.of();
    private LocalDateTime latestNight;
    private long messages;

    private YearReviewActivity() {
    }

    private void add(LocalDateTime local, long count) {
        var time = local.toLocalTime();
        messages += count;
        if (isWeekend(local.toLocalDate())) weekendDays.add(local.toLocalDate());
        if (isNight(time)) {
            // the hours after midnight still belong to the evening before
            nights.add(local.minusSeconds(MORNING_STARTS.toSecondOfDay()).toLocalDate());
            if (latestNight == null || secondsIntoDay(time) >= secondsIntoDay(latestNight.toLocalTime())) latestNight = local;
        } else if (time.isBefore(EARLY_ENDS)) {
            earlyMornings.add(local.toLocalDate());
        }
    }

    /** Days with at least one message, in order. */
    public List<Day> days() {
        return days;
    }

    public long messages() {
        return messages;
    }

    public boolean isEmpty() {
        return days.isEmpty();
    }

    public int longestStreak() {
        int longest = 0;
        int current = 0;
        LocalDate previous = null;
        for (var day : days) {
            current = previous != null && previous.plusDays(1).equals(day.date()) ? current + 1 : 1;
            longest = Math.max(longest, current);
            previous = day.date();
        }
        return longest;
    }

    /** Null when no single day stands out. */
    public Day busiestDay() {
        var ranked = days.stream().sorted(Comparator.comparingLong(Day::messages).reversed()).limit(2).toList();
        if (ranked.isEmpty() || ranked.size() == 2 && ranked.get(0).messages() == ranked.get(1).messages()) return null;
        return ranked.getFirst();
    }

    /** The month with most active days; null unless it is ahead of every other month by at least that many days. */
    public Month busiestMonth(int leadDays) {
        var months = activeDaysByMonth().entrySet().stream().sorted(Map.Entry.<Month, Integer>comparingByValue().reversed()).toList();
        if (months.isEmpty()) return null;
        int runnerUp = months.size() == 1 ? 0 : months.get(1).getValue();
        return months.getFirst().getValue() - runnerUp >= leadDays ? months.getFirst().getKey() : null;
    }

    public int activeMonths() {
        return activeDaysByMonth().size();
    }

    /** No month was left out between the first and the last active one. */
    public boolean isMonthAfterMonth() {
        return !days.isEmpty() && days.getLast().date().getMonthValue() - days.getFirst().date().getMonthValue() + 1 == activeMonths();
    }

    private Map<Month, Integer> activeDaysByMonth() {
        var months = new EnumMap<Month, Integer>(Month.class);
        for (var day : days) months.merge(day.date().getMonth(), 1, Integer::sum);
        return months;
    }

    /** The message written deepest into a night, i.e. between 22:00 and 05:00; null when there was none. */
    public LocalDateTime latestNight() {
        return latestNight;
    }

    /** Share of the active days that ended with a message between 22:00 and 05:00. */
    public double nightShare() {
        return share(nights);
    }

    /** Share of the active days with a message between 05:00 and 08:00. */
    public double earlyShare() {
        return share(earlyMornings);
    }

    public double weekendShare() {
        return share(weekendDays);
    }

    private double share(Set<LocalDate> some) {
        return days.isEmpty() ? 0 : (double) some.size() / days.size();
    }

    public record Day(LocalDate date, long messages) {
    }
}
