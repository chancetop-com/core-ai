package ai.core.api.server.yearreview;

import core.framework.api.json.Property;
import core.framework.api.validate.NotNull;

/**
 * @author Xander
 */
public class GetYearReviewLetterResponse {
    /** The personal letter is still being written, ask again. */
    @NotNull
    @Property(name = "pending")
    public Boolean pending;

    /** Empty while the letter is pending, and when none could be written. */
    @Property(name = "letter")
    public YearReviewLetterView letter;
}
