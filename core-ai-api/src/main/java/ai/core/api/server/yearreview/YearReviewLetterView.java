package ai.core.api.server.yearreview;

import core.framework.api.json.Property;
import core.framework.api.validate.NotNull;

/**
 * One sentence about the past year and one wish for the next, in both languages of the product's users.
 *
 * @author Xander
 */
public class YearReviewLetterView {
    /** zh or en: the language the person mostly writes in; empty when there is nothing to tell it from. */
    @Property(name = "language")
    public String language;

    @NotNull
    @Property(name = "zh")
    public YearReviewLetterTextView zh;

    @NotNull
    @Property(name = "en")
    public YearReviewLetterTextView en;

    public static class YearReviewLetterTextView {
        @NotNull
        @Property(name = "sentence")
        public String sentence;

        @NotNull
        @Property(name = "wish")
        public String wish;
    }
}
