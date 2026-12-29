package ai.core.server.yearreview;

import ai.core.server.util.JsonSanitizer;
import ai.core.utils.JsonUtil;
import core.framework.db.Database;
import core.framework.inject.Inject;

import java.time.Duration;
import java.util.Optional;

/**
 * @author Xander
 */
public class PgYearReviewLetterStore implements YearReviewLetterStore {
    static final int MAX_ATTEMPTS = 3;
    // longer than a writer can take: two answers, each with the provider's own retries
    static final Duration ABANDONED_AFTER = Duration.ofMinutes(10);
    static final Duration RETRY_AFTER = Duration.ofHours(1);
    // keeps a letter from being written over and over while its person is still filling the last days of the year
    static final Duration REPLACE_AFTER = Duration.ofDays(1);

    private static final String TABLE = "app.year_review_letters";
    private static final String WRITING = "WRITING";
    private static final String READY = "READY";
    private static final String FAILED = "FAILED";
    private static final String OWN_CLAIM = " WHERE user_id = ? AND review_year = ? AND claim_token = ?";
    private static final String CLAIM = "INSERT INTO " + TABLE + " AS l (user_id, review_year, status, claim_token, claimed_at,"
        + " attempts, prompt_version, basis) VALUES (?, ?, ?, ?, now(), 1, ?, ?)"
        + " ON CONFLICT (user_id, review_year) DO UPDATE SET status = EXCLUDED.status, claim_token = EXCLUDED.claim_token,"
        + " claimed_at = EXCLUDED.claimed_at, prompt_version = EXCLUDED.prompt_version, basis = EXCLUDED.basis,"
        + " attempts = CASE WHEN l.status = ? THEN 1 ELSE l.attempts + 1 END, error = NULL, completed_at = NULL"
        // a replica of an older release never replaces what a newer one wrote
        + " WHERE l.prompt_version <= EXCLUDED.prompt_version AND ("
        + "(l.status = ? AND l.claimed_at < now() - make_interval(secs => ?))"
        + " OR (l.status <> ? AND l.prompt_version < EXCLUDED.prompt_version)"
        + " OR (l.status = ? AND l.basis <> EXCLUDED.basis AND l.claimed_at < now() - make_interval(secs => ?))"
        + " OR (l.status = ? AND (l.attempts < ? OR l.claimed_at < now() - make_interval(secs => ?))))";

    @Inject
    Database database;

    @Override
    public Optional<StoredLetter> get(String userId, int year) {
        var sql = "SELECT status, claim_token, letter::text AS letter,"
            + " claimed_at < now() - make_interval(secs => ?) AS abandoned FROM " + TABLE + " WHERE user_id = ? AND review_year = ?";
        return database.selectOne(sql, PgYearReviewLetterRow.class, seconds(ABANDONED_AFTER), userId, year).map(this::toLetter);
    }

    private StoredLetter toLetter(PgYearReviewLetterRow row) {
        var letter = row.letter == null ? null : JsonUtil.fromJson(YearReviewLetter.class, row.letter);
        return new StoredLetter(row.claimToken, !row.abandoned && WRITING.equals(row.status), letter);
    }

    @Override
    public boolean claim(String userId, int year, Claim claim) {
        return database.execute(CLAIM, userId, year, WRITING, claim.token(), claim.promptVersion(), claim.basis(), READY,
            WRITING, seconds(ABANDONED_AFTER), WRITING, READY, seconds(REPLACE_AFTER), FAILED, MAX_ATTEMPTS, seconds(RETRY_AFTER)) > 0;
    }

    @Override
    public boolean renew(String userId, int year, String claimToken) {
        return database.execute("UPDATE " + TABLE + " SET claimed_at = now()" + OWN_CLAIM + " AND status = ?", userId, year, claimToken, WRITING) > 0;
    }

    @Override
    public boolean complete(String userId, int year, String claimToken, YearReviewLetter letter) {
        return database.execute("UPDATE " + TABLE + " SET status = ?, letter = ?::jsonb, completed_at = now()" + OWN_CLAIM + " AND status = ?",
            READY, JsonSanitizer.json(JsonUtil.toJson(letter)), userId, year, claimToken, WRITING) > 0;
    }

    @Override
    public void fail(String userId, int year, String claimToken, String error) {
        database.execute("UPDATE " + TABLE + " SET status = ?, error = ?, completed_at = now()" + OWN_CLAIM + " AND status = ?",
            FAILED, JsonSanitizer.text(error), userId, year, claimToken, WRITING);
    }

    @Override
    public void discard(String userId, int year, String claimToken) {
        database.execute("DELETE FROM " + TABLE + OWN_CLAIM, userId, year, claimToken);
    }

    private double seconds(Duration duration) {
        return duration.toSeconds();
    }
}
