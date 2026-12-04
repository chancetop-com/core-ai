package ai.core.server.speech;

import core.framework.db.Database;
import core.framework.db.UncheckedSQLException;
import core.framework.inject.Inject;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.function.Predicate;

/**
 * PostgreSQL store over {@code app.speech_voices}. Quota counting and the insert share one transaction
 * guarded by a per-owner advisory lock; multi-pod reconciliation claims rows with
 * {@code FOR UPDATE SKIP LOCKED}.
 *
 * @author stephen
 */
public class PgSpeechVoiceStore implements SpeechVoiceStore {
    private static final String TABLE = "app.speech_voices";
    private static final String COLUMNS = "id, owner_user_id, display_name, description, provider, azure_region, azure_endpoint, "
            + "azure_project_id, azure_consent_id, azure_personal_voice_id, speaker_profile_id, consent_status, "
            + "consent_failure_code, consent_cleaned_at, base_model, locale, voice_talent_name, company_name, sample_count, "
            + "sample_total_bytes, status, failure_code, failure_message, last_refreshed_at, created_at, updated_at, deleted_at";
    private static final String SELECT = "SELECT " + COLUMNS + " FROM " + TABLE;
    private static final String ACTIVE_STATUSES = "status IN (?, ?, ?)";
    private static final String CREATION_WINDOW = "created_at > now() - make_interval(hours => 1)";

    @Inject
    Database database;

    @Override
    public Optional<PgSpeechVoiceRow> get(String id) {
        return database.selectOne(SELECT + " WHERE id = ?", PgSpeechVoiceRow.class, id);
    }

    @Override
    public Optional<PgSpeechVoiceRow> findActiveByName(String ownerUserId, String displayName) {
        return database.selectOne(SELECT + " WHERE owner_user_id = ? AND lower(display_name) = lower(?) AND deleted_at IS NULL "
                + "AND status <> ? ORDER BY created_at DESC LIMIT 1", PgSpeechVoiceRow.class, ownerUserId, displayName,
                SpeechVoiceStatus.FAILED);
    }

    @Override
    public InsertOutcome insert(PgSpeechVoiceRow row, int maxActive, int maxCreationsPerHour) {
        try (var transaction = database.beginTransaction()) {
            database.selectOne("SELECT count(*) AS total FROM (SELECT pg_advisory_xact_lock(hashtext(?))) AS owner_lock",
                    PgSpeechVoiceCountRow.class, row.ownerUserId);
            if (maxActive > 0 && count("owner_user_id = ? AND deleted_at IS NULL AND " + ACTIVE_STATUSES, row.ownerUserId,
                    SpeechVoiceStatus.CREATING_CONSENT, SpeechVoiceStatus.CREATING_VOICE, SpeechVoiceStatus.READY) >= maxActive) {
                return InsertOutcome.QUOTA_EXCEEDED;
            }
            if (maxCreationsPerHour > 0 && count("owner_user_id = ? AND " + CREATION_WINDOW, row.ownerUserId) >= maxCreationsPerHour) {
                return InsertOutcome.RATE_LIMITED;
            }
            database.execute("INSERT INTO " + TABLE + " (" + COLUMNS + ") VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, "
                            + "?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    row.id, row.ownerUserId, row.displayName, row.description, row.provider, row.azureRegion, row.azureEndpoint,
                    row.azureProjectId, row.azureConsentId, row.azurePersonalVoiceId, row.speakerProfileId, row.consentStatus,
                    row.consentFailureCode, row.consentCleanedAt, row.baseModel, row.locale, row.voiceTalentName, row.companyName,
                    row.sampleCount, row.sampleTotalBytes, row.status, row.failureCode, row.failureMessage, row.lastRefreshedAt,
                    row.createdAt, row.updatedAt, row.deletedAt);
            transaction.commit();
            return InsertOutcome.INSERTED;
        } catch (UncheckedSQLException e) {
            if (e.errorType == UncheckedSQLException.ErrorType.INTEGRITY_CONSTRAINT_VIOLATION) return InsertOutcome.NAME_DUPLICATE;
            throw e;
        }
    }

    @Override
    public List<PgSpeechVoiceRow> list(String ownerUserId, SpeechVoiceStatus status, int limit) {
        var sql = new StringBuilder(SELECT.length() + 128).append(SELECT).append(" WHERE deleted_at IS NULL");
        var params = new ArrayList<>();
        if (ownerUserId != null) {
            sql.append(" AND owner_user_id = ?");
            params.add(ownerUserId);
        }
        if (status != null) {
            sql.append(" AND status = ?");
            params.add(status);
        }
        sql.append(" ORDER BY created_at DESC LIMIT ?");
        params.add(limit);
        return database.select(sql.toString(), PgSpeechVoiceRow.class, params.toArray());
    }

    @Override
    public boolean updateIf(String id, Predicate<PgSpeechVoiceRow> guard, Consumer<PgSpeechVoiceRow> mutator) {
        try (var transaction = database.beginTransaction()) {
            var row = database.selectOne(SELECT + " WHERE id = ? FOR UPDATE", PgSpeechVoiceRow.class, id).orElse(null);
            if (row == null || !guard.test(row)) {
                transaction.commit();
                return false;
            }
            mutator.accept(row);
            write(row);
            transaction.commit();
            return true;
        }
    }

    @Override
    public boolean claimRefresh(String id, Duration throttle) {
        return database.execute("UPDATE " + TABLE + " SET last_refreshed_at = now() WHERE id = ? "
                        + "AND (last_refreshed_at IS NULL OR last_refreshed_at < now() - make_interval(secs => ?))",
                id, (double) throttle.toSeconds()) > 0;
    }

    @Override
    public List<PgSpeechVoiceRow> claimStale(SpeechVoiceStatus status, Duration updatedBefore, Duration refreshedBefore, int limit) {
        return claim(" WHERE deleted_at IS NULL AND status = ? AND updated_at < now() - make_interval(secs => ?) "
                        + "AND COALESCE(last_refreshed_at, created_at) < now() - make_interval(secs => ?) "
                        + "ORDER BY updated_at LIMIT ? FOR UPDATE SKIP LOCKED",
                status, (double) updatedBefore.toSeconds(), (double) refreshedBefore.toSeconds(), limit);
    }

    @Override
    public List<PgSpeechVoiceRow> claimFailedConsentCleanup(Duration refreshedBefore, int limit) {
        return claim(" WHERE deleted_at IS NULL AND status = ? AND consent_cleaned_at IS NULL "
                        + "AND COALESCE(last_refreshed_at, created_at) < now() - make_interval(secs => ?) "
                        + "ORDER BY updated_at LIMIT ? FOR UPDATE SKIP LOCKED",
                SpeechVoiceStatus.FAILED, (double) refreshedBefore.toSeconds(), limit);
    }

    @Override
    public int anonymizeDeleted(Duration deletedBefore, int limit) {
        return database.execute("UPDATE " + TABLE + " SET voice_talent_name = ?, company_name = ? WHERE id IN ("
                        + "SELECT id FROM " + TABLE + " WHERE status = ? AND deleted_at < now() - make_interval(secs => ?) "
                        + "AND (length(voice_talent_name) > 0 OR length(company_name) > 0) ORDER BY deleted_at LIMIT ? FOR UPDATE SKIP LOCKED)",
                "", "", SpeechVoiceStatus.DELETED, (double) deletedBefore.toSeconds(), limit);
    }

    private List<PgSpeechVoiceRow> claim(String clause, Object... params) {
        try (var transaction = database.beginTransaction()) {
            var rows = database.select(SELECT + clause, PgSpeechVoiceRow.class, params);
            for (var row : rows) {
                database.execute("UPDATE " + TABLE + " SET last_refreshed_at = now() WHERE id = ?", row.id);
            }
            transaction.commit();
            return rows;
        }
    }

    private long count(String condition, Object... params) {
        var row = database.selectOne("SELECT count(*) AS total FROM " + TABLE + " WHERE " + condition, PgSpeechVoiceCountRow.class, params)
                .orElse(null);
        return row == null || row.total == null ? 0L : row.total;
    }

    private void write(PgSpeechVoiceRow row) {
        database.execute("UPDATE " + TABLE + " SET owner_user_id = ?, display_name = ?, description = ?, provider = ?, azure_region = ?, "
                        + "azure_endpoint = ?, azure_project_id = ?, azure_consent_id = ?, azure_personal_voice_id = ?, "
                        + "speaker_profile_id = ?, consent_status = ?, consent_failure_code = ?, consent_cleaned_at = ?, base_model = ?, "
                        + "locale = ?, voice_talent_name = ?, company_name = ?, sample_count = ?, sample_total_bytes = ?, status = ?, "
                        + "failure_code = ?, failure_message = ?, last_refreshed_at = ?, created_at = ?, updated_at = ?, deleted_at = ? "
                        + "WHERE id = ?",
                row.ownerUserId, row.displayName, row.description, row.provider, row.azureRegion, row.azureEndpoint,
                row.azureProjectId, row.azureConsentId, row.azurePersonalVoiceId, row.speakerProfileId, row.consentStatus,
                row.consentFailureCode, row.consentCleanedAt, row.baseModel, row.locale, row.voiceTalentName, row.companyName,
                row.sampleCount, row.sampleTotalBytes, row.status, row.failureCode, row.failureMessage, row.lastRefreshedAt,
                row.createdAt, row.updatedAt, row.deletedAt, row.id);
    }
}