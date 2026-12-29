package ai.core.server.yearreview;

import ai.core.utils.JsonUtil;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.format.TextStyle;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * What a letter may say about a year, in words only. No count is ever handed to the model, so a letter cannot get one
 * wrong; the page shows the numbers itself. The facts are coarse on purpose: they stay the same when a few chats are
 * added, and a letter is only written again when one of them really changes. Names of agents are left out: other people
 * choose them.
 *
 * @author Xander
 */
public record YearReviewLetterFacts(Map<String, Object> values) {
    static final String WHEN = "when_they_came";
    private static final double OFTEN = 0.25;
    private static final int CLEAR_LEAD_DAYS = 2;

    public static YearReviewLetterFacts of(YearReviewStats stats) {
        var activity = stats.activity();
        var values = new LinkedHashMap<String, Object>();
        var when = whenTheyCame(activity);
        if (!when.isEmpty()) values.put(WHEN, when);
        values.put("how_often", howOften(activity));
        var month = activity.busiestMonth(CLEAR_LEAD_DAYS);
        if (month != null) values.put("busiest_month", month.getDisplayName(TextStyle.FULL, Locale.ENGLISH));
        var made = made(stats.creations());
        if (!made.isEmpty()) values.put("made", made);
        return new YearReviewLetterFacts(values);
    }

    /** Empty for ordinary working hours, which say nothing about a person. */
    private static List<String> whenTheyCame(YearReviewActivity activity) {
        var times = new ArrayList<String>();
        if (activity.nightShare() >= OFTEN) times.add("often late in the evening or at night");
        if (activity.earlyShare() >= OFTEN) times.add("often early in the morning");
        if (activity.weekendShare() >= OFTEN) times.add("often at weekends");
        return times;
    }

    private static String howOften(YearReviewActivity activity) {
        int days = activity.days().size();
        if (days < 5) return "only on a few days so far";
        if (days < 30) return "on a number of days";
        if (activity.activeMonths() < 4) return "very often within a few months";
        return activity.isMonthAfterMonth() ? "regularly, month after month" : "again and again over the year";
    }

    private static List<String> made(YearReviewStats.Creations creations) {
        var made = new ArrayList<String>();
        if (creations.images() > 0) made.add("images");
        if (creations.videos() > 0) made.add("videos");
        if (creations.agents() > 0) made.add("AI agents of their own");
        return made;
    }

    /** Changes exactly when one of the facts does. */
    public String basis() {
        try {
            var digest = MessageDigest.getInstance("SHA-256").digest(JsonUtil.toJson(values).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
