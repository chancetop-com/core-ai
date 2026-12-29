package ai.core.server.yearreview;

import ai.core.server.yearreview.YearReviewLetter.Text;
import ai.core.server.yearreview.YearReviewStats.Conversations;
import ai.core.server.yearreview.YearReviewStats.Creations;
import ai.core.server.yearreview.YearReviewStats.FavouriteAgent;
import ai.core.server.yearreview.YearReviewStatsStore.MessageSlot;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;

final class YearReviewFixtures {
    static final ZoneId SHANGHAI = ZoneId.of("Asia/Shanghai");
    static final YearReviewPeriod PERIOD = YearReviewPeriod.of(2026, "Asia/Shanghai", Instant.parse("2026-12-30T04:00:00Z")).orElseThrow();
    static final Creations NOTHING_MADE = new Creations(0, 0, 0);
    private static final LocalDate MONDAY = LocalDate.of(2026, 4, 20);

    /** One message at that time on each of the days, starting on a day and skipping some in between. */
    static YearReviewActivity activity(LocalDate start, int days, int everyDays, LocalTime time) {
        var slots = IntStream.range(0, days)
            .mapToObj(i -> new MessageSlot(start.plusDays((long) i * everyDays).atTime(time).atZone(SHANGHAI), 1))
            .toList();
        return YearReviewActivity.of(slots, SHANGHAI);
    }

    static YearReviewStats stats(YearReviewActivity activity, Creations creations) {
        return stats(activity, creations, 1);
    }

    private static YearReviewStats stats(YearReviewActivity activity, Creations creations, int distinctAgents) {
        return new YearReviewStats(PERIOD, activity, new Conversations(activity.days().size(), distinctAgents, new FavouriteAgent("Menu writer", false)), creations, null);
    }

    /** A year for every trait. */
    static Map<YearReviewTrait, YearReviewStats> oneOfEach() {
        var years = new EnumMap<YearReviewTrait, YearReviewStats>(YearReviewTrait.class);
        var weekly = activity(MONDAY, 20, 7, LocalTime.NOON);
        years.put(YearReviewTrait.EMPTY, stats(YearReviewActivity.of(List.of(), SHANGHAI), NOTHING_MADE));
        years.put(YearReviewTrait.HANDS_ON, stats(YearReviewActivity.of(List.of(), SHANGHAI), new Creations(1, 0, 1)));
        years.put(YearReviewTrait.FIRST_STEPS, stats(activity(MONDAY, 4, 7, LocalTime.NOON), NOTHING_MADE));
        years.put(YearReviewTrait.MAKER, stats(weekly, new Creations(9, 1, 0)));
        years.put(YearReviewTrait.BUILDER, stats(weekly, new Creations(1, 0, 2)));
        years.put(YearReviewTrait.NIGHT, stats(activity(MONDAY, 20, 7, LocalTime.of(23, 30)), NOTHING_MADE));
        years.put(YearReviewTrait.EARLY, stats(activity(MONDAY, 20, 7, LocalTime.of(6, 30)), NOTHING_MADE));
        years.put(YearReviewTrait.WEEKEND, stats(activity(MONDAY.plusDays(5), 20, 7, LocalTime.NOON), NOTHING_MADE));
        years.put(YearReviewTrait.STREAK, stats(activity(MONDAY, 12, 1, LocalTime.NOON), NOTHING_MADE));
        years.put(YearReviewTrait.EXPLORER, stats(weekly, NOTHING_MADE, 6));
        years.put(YearReviewTrait.REGULAR, stats(weekly, NOTHING_MADE));
        years.put(YearReviewTrait.OCCASIONAL, stats(activity(MONDAY, 6, 7, LocalTime.NOON), NOTHING_MADE));
        return years;
    }

    static YearReviewLetter letter() {
        var letter = new YearReviewLetter();
        letter.zh = Text.of("你常在夜深的时候打开对话框，问题一个接着一个。", "愿 2027 年灵感来得早些，夜晚留给你自己。");
        letter.en = Text.of("You often opened a chat late and let one question lead to the next.", "May good ideas come earlier in 2027 and leave the evenings to you.");
        return letter;
    }

    private YearReviewFixtures() {
    }
}
