package ai.core.server.speech;

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.function.Predicate;

/**
 * Persistence of cloned voice profiles. Every state change goes through {@link #updateIf} so a guard
 * and the mutation run under one row lock, which is what makes delete single-winner and keeps the
 * request path, the lazy refresh and the reconciliation job from clobbering each other.
 *
 * @author stephen
 */
public interface SpeechVoiceStore {
    Optional<PgSpeechVoiceRow> get(String id);

    Optional<PgSpeechVoiceRow> findActiveByName(String ownerUserId, String displayName);

    /** Counts active profiles and inserts in one transaction, serialized per owner. */
    InsertOutcome insert(PgSpeechVoiceRow row, int maxActive, int maxCreationsPerHour);

    /** Rows not yet deleted, newest first; a null owner lists every user, a null status every status. */
    List<PgSpeechVoiceRow> list(String ownerUserId, SpeechVoiceStatus status, int limit);

    /** Applies the mutator when the guard holds on the locked row; false when absent or the guard rejects. */
    boolean updateIf(String id, Predicate<PgSpeechVoiceRow> guard, Consumer<PgSpeechVoiceRow> mutator);

    /**
     * Stamps {@code last_refreshed_at} and returns true only when the previous stamp is older than the
     * throttle, so concurrent pollers and pods advance a profile at most once per window.
     */
    boolean claimRefresh(String id, Duration throttle);

    /**
     * Locks up to {@code limit} rows of the status that were last updated before {@code updatedBefore}
     * and last refreshed before {@code refreshedBefore} (skipping rows other pods hold), stamps them
     * as refreshed so the next poll skips them, and returns them.
     */
    List<PgSpeechVoiceRow> claimStale(SpeechVoiceStatus status, Duration updatedBefore, Duration refreshedBefore, int limit);

    /** Same claim for failed profiles whose provider-side consent has not been cleaned up yet. */
    List<PgSpeechVoiceRow> claimFailedConsentCleanup(Duration refreshedBefore, int limit);

    /** Blanks talent and company names of profiles deleted before the cutoff; returns the number of rows changed. */
    int anonymizeDeleted(Duration deletedBefore, int limit);

    enum InsertOutcome {
        INSERTED,
        QUOTA_EXCEEDED,
        RATE_LIMITED,
        NAME_DUPLICATE
    }
}