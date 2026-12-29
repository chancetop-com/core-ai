package ai.core.server.yearreview;

import java.util.Optional;

/**
 * One letter per person and year. Several replicas may be asked for the same letter at once: whoever wins the claim
 * writes it, and only the current claim may finish the row, so a slow or restarted writer cannot overwrite a newer one.
 * A finished letter stays readable while it is being replaced.
 *
 * @author Xander
 */
public interface YearReviewLetterStore {
    Optional<StoredLetter> get(String userId, int year);

    /**
     * Starts the first letter, replaces one that is out of date, or takes over one that was abandoned or failed.
     *
     * @return false when somebody else is writing, or when it is too early to try or to write again
     */
    boolean claim(String userId, int year, Claim claim);

    /** Called when the writing really begins, which can be a while after the claim. @return false when the claim was lost */
    boolean renew(String userId, int year, String claimToken);

    /** @return false when the claim was lost in the meantime */
    boolean complete(String userId, int year, String claimToken, YearReviewLetter letter);

    void fail(String userId, int year, String claimToken, String error);

    /** Forgets the letter and any attempt to replace it, unless there is a newer claim. */
    void discard(String userId, int year, String claimToken);

    record Claim(String token, int promptVersion, String basis) {
    }

    /**
     * @param writing somebody is writing right now
     * @param letter  the last one that was finished; null before the first
     */
    record StoredLetter(String claimToken, boolean writing, YearReviewLetter letter) {
    }
}
