package ai.core.api.server.yearreview;

import core.framework.api.json.Property;
import core.framework.api.validate.NotNull;

import java.time.LocalDate;
import java.util.List;

/**
 * @author Xander
 */
public class YearReviewView {
    @NotNull
    @Property(name = "year")
    public Integer year;

    @NotNull
    @Property(name = "time_zone")
    public String timeZone;

    /** Last day that is counted: today while the year is still running, 31 December afterwards. */
    @NotNull
    @Property(name = "through")
    public LocalDate through;

    /** The day this server began to keep chats, when that was after the year had begun: earlier days are unknown, not empty. */
    @Property(name = "records_since")
    public LocalDate recordsSince;

    /** Days with at least one message the person wrote, in order; days without one are left out. */
    @NotNull
    @Property(name = "days")
    public List<YearReviewDayView> days;

    @NotNull
    @Property(name = "messages")
    public Long messages;

    @NotNull
    @Property(name = "conversations")
    public Long conversations;

    @NotNull
    @Property(name = "longest_streak")
    public Integer longestStreak;

    @Property(name = "busiest_day")
    public YearReviewDayView busiestDay;

    @Property(name = "latest_night")
    public YearReviewNightView latestNight;

    /** The agent the person wrote to most; empty when it was deleted or is no longer theirs to see. */
    @Property(name = "favourite_agent")
    public YearReviewFavouriteAgentView favouriteAgent;

    /** Times the person had pictures made; one time can bring several. */
    @NotNull
    @Property(name = "images")
    public Long images;

    /** Times the person had a video made. */
    @NotNull
    @Property(name = "videos")
    public Long videos;

    @NotNull
    @Property(name = "agents_built")
    public Long agentsBuilt;

    /** The personal letter, or a ready-made one while letter_pending is set or when none could be written. */
    @NotNull
    @Property(name = "letter")
    public YearReviewLetterView letter;

    @NotNull
    @Property(name = "letter_pending")
    public Boolean letterPending;

    @NotNull
    @Property(name = "blessing")
    public YearReviewBlessingView blessing;

    public static class YearReviewDayView {
        @NotNull
        @Property(name = "date")
        public LocalDate date;

        @NotNull
        @Property(name = "messages")
        public Long messages;
    }

    public static class YearReviewNightView {
        /** Calendar day of the message, so 02:47 belongs to the morning it was written in. */
        @NotNull
        @Property(name = "date")
        public LocalDate date;

        /** HH:mm */
        @NotNull
        @Property(name = "time")
        public String time;
    }

    /** Four Chinese characters that suit the person's year, and what they mean in English. */
    public static class YearReviewBlessingView {
        @NotNull
        @Property(name = "characters")
        public String characters;

        @NotNull
        @Property(name = "meaning")
        public String meaning;
    }

    public static class YearReviewFavouriteAgentView {
        @NotNull
        @Property(name = "name")
        public String name;

        /** The assistant everybody gets; show it as the person's own instead of by name. */
        @NotNull
        @Property(name = "personal_assistant")
        public Boolean personalAssistant;
    }
}
