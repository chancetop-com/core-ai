package ai.core.server.yearreview;

import ai.core.server.yearreview.YearReviewLetter.Origin;
import ai.core.server.yearreview.YearReviewLetterStore.Claim;
import ai.core.server.yearreview.YearReviewLetterStore.StoredLetter;
import core.framework.inject.Inject;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.UUID;
import java.util.concurrent.Executor;
import java.util.concurrent.Semaphore;

/**
 * Finds the letter of a review, or shows a ready-made one while the first personal letter is written in the background.
 * A letter is kept until a chat it was written from is deleted. When the facts about the year change it is written again,
 * and the old one stays in place until the new one is there.
 *
 * @author Xander
 */
public class YearReviewLetterService {
    private static final Logger LOGGER = LoggerFactory.getLogger(YearReviewLetterService.class);
    // too little to say anything personal about
    private static final int MIN_MESSAGES = 3;
    private static final int MAX_TOPICS = 20;
    private static final int MAX_WRITERS = 8;

    private static String describe(Exception error) {
        // provider errors can quote the request, so only the kind of error is kept
        return error instanceof YearReviewLetterException ? error.getMessage() : error.getClass().getSimpleName();
    }

    private final Semaphore writers = new Semaphore(MAX_WRITERS);

    @Inject
    YearReviewLetterStore letterStore;
    @Inject
    YearReviewStatsStore statsStore;
    @Inject
    YearReviewLetterWriter writer;

    // A task of the framework's executor prints everything it logged, down to the request to the model and its key, as
    // soon as one warning comes up or it takes too long. A thread of its own has no such log.
    Executor background = task -> Thread.ofVirtual().name("year-review-letter").start(task);

    public CurrentLetter letter(String userId, YearReviewStats stats) {
        int year = stats.period().year();
        var stored = stored(userId, year);
        if (stats.activity().messages() < MIN_MESSAGES) {
            if (stored != null) letterStore.discard(userId, year, stored.claimToken());
            return new CurrentLetter(YearReviewReadyMadeLetters.pick(userId, stats, null), false);
        }
        var letter = stored == null ? null : stored.letter();
        var origin = origin(stats);
        if (letter != null && isUpToDate(letter.origin, origin)) return new CurrentLetter(letter, false);

        var topics = YearReviewTopics.of(statsStore.conversationTitles(userId, stats.period().from(), stats.period().to(), MAX_TOPICS));
        origin.conversations = topics.conversationIds();
        var readyMade = YearReviewReadyMadeLetters.pick(userId, stats, topics.language());
        if (startWriting(userId, stats, origin, topics)) return letter == null ? new CurrentLetter(readyMade, true) : new CurrentLetter(letter, false);
        // somebody else is writing or has just finished, or it is too early to try again
        var current = progress(userId, year);
        return current.letter() == null ? new CurrentLetter(readyMade, current.pending()) : current;
    }

    /** What has become of a pending letter. */
    public CurrentLetter progress(String userId, int year) {
        var stored = stored(userId, year);
        if (stored == null) return new CurrentLetter(null, false);
        return new CurrentLetter(stored.letter(), stored.letter() == null && stored.writing());
    }

    /** What was written from a chat is forgotten together with the chat. */
    private StoredLetter stored(String userId, int year) {
        var stored = letterStore.get(userId, year).orElse(null);
        if (stored == null || stored.letter() == null || statsStore.allStillThere(stored.letter().origin.conversations)) return stored;
        letterStore.discard(userId, year, stored.claimToken());
        return null;
    }

    private Origin origin(YearReviewStats stats) {
        var origin = new Origin();
        origin.promptVersion = YearReviewLetterWriter.PROMPT_VERSION;
        origin.basis = YearReviewLetterFacts.of(stats).basis();
        return origin;
    }

    private boolean isUpToDate(Origin written, Origin now) {
        return written.promptVersion >= now.promptVersion && written.basis.equals(now.basis);
    }

    private boolean startWriting(String userId, YearReviewStats stats, Origin origin, YearReviewTopics topics) {
        var token = UUID.randomUUID().toString();
        if (!letterStore.claim(userId, stats.period().year(), new Claim(token, origin.promptVersion, origin.basis))) return false;
        background.execute(() -> write(userId, stats, token, origin, topics));
        return true;
    }

    @SuppressFBWarnings("REC_CATCH_EXCEPTION")
    private void write(String userId, YearReviewStats stats, String token, Origin origin, YearReviewTopics topics) {
        int year = stats.period().year();
        writers.acquireUninterruptibly();
        try {
            if (!letterStore.renew(userId, year, token)) return;
            var kept = letterStore.complete(userId, year, token, personalLetter(userId, stats, origin, topics));
            LOGGER.info("year review letter written, year={}, kept={}", year, kept);
        } catch (Exception e) {
            LOGGER.warn("year review letter could not be written, year={}, error={}", year, describe(e));
            letterStore.fail(userId, year, token, describe(e));
        } finally {
            writers.release();
        }
    }

    private YearReviewLetter personalLetter(String userId, YearReviewStats stats, Origin origin, YearReviewTopics topics) {
        var letter = writer.write(userId, stats, topics);
        if (!statsStore.allStillThere(origin.conversations)) throw new YearReviewLetterException("a chat was deleted in the meantime");
        letter.origin = origin;
        return letter;
    }

    /**
     * @param letter  the personal letter, or the ready-made one standing in for it; null only while asking for progress
     * @param pending the first personal letter is being written
     */
    public record CurrentLetter(YearReviewLetter letter, boolean pending) {
    }
}
