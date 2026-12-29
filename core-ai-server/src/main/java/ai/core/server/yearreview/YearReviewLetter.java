package ai.core.server.yearreview;

import java.util.List;

/**
 * The personal part of a review, stored as JSON.
 *
 * @author Xander
 */
public class YearReviewLetter {
    /** zh or en, null when there is nothing to tell it from */
    public String language;

    public Text zh;

    public Text en;

    /** null for a ready-made letter */
    public Origin origin;

    public static class Text {
        public static Text of(String sentence, String wish) {
            var text = new Text();
            text.sentence = sentence;
            text.wish = wish;
            return text;
        }

        public String sentence;

        public String wish;
    }

    /** What a letter was written from. */
    public static class Origin {
        public Integer promptVersion;

        /** see {@link YearReviewLetterFacts#basis()} */
        public String basis;

        /** conversations whose titles were used; the letter is thrown away when one of them is deleted */
        public List<String> conversations;
    }
}
