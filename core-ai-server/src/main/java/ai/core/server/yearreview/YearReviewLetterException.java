package ai.core.server.yearreview;

import java.io.Serial;

/**
 * There is no letter that could be shown. The message says why, and never quotes what was sent to the model or answered.
 *
 * @author Xander
 */
public class YearReviewLetterException extends RuntimeException {
    @Serial
    private static final long serialVersionUID = 1L;

    public YearReviewLetterException(String message) {
        super(message);
    }

    public YearReviewLetterException(String message, Throwable cause) {
        super(message, cause);
    }
}
