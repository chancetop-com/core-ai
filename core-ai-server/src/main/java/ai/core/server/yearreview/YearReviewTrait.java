package ai.core.server.yearreview;

/**
 * The most recognisable thing about somebody's year, used to pick a ready-made letter that is true for them.
 *
 * @author Xander
 */
public enum YearReviewTrait {
    EMPTY,
    /** made something, but wrote no message that counts */
    HANDS_ON,
    FIRST_STEPS,
    MAKER,
    BUILDER,
    NIGHT,
    EARLY,
    WEEKEND,
    STREAK,
    EXPLORER,
    REGULAR,
    OCCASIONAL;

    private static final double OFTEN = 0.25;

    public static YearReviewTrait of(YearReviewStats stats) {
        if (stats.isEmpty()) return EMPTY;
        if (stats.activity().isEmpty()) return HANDS_ON;
        var creations = stats.creations();
        long media = creations.images() + creations.videos();
        if (media >= 10 && media >= stats.activity().messages() * OFTEN) return MAKER;
        if (creations.agents() >= 2) return BUILDER;
        if (stats.activity().days().size() < 5) return FIRST_STEPS;
        return ofRhythm(stats);
    }

    private static YearReviewTrait ofRhythm(YearReviewStats stats) {
        var activity = stats.activity();
        if (activity.nightShare() >= OFTEN) return NIGHT;
        if (activity.earlyShare() >= OFTEN) return EARLY;
        if (activity.weekendShare() >= OFTEN) return WEEKEND;
        if (activity.longestStreak() >= 10) return STREAK;
        if (stats.conversations().distinctAgents() >= 6) return EXPLORER;
        return activity.activeMonths() >= 4 ? REGULAR : OCCASIONAL;
    }
}
