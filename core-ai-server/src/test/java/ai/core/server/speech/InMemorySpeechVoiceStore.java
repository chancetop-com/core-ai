package ai.core.server.speech;

import java.time.Duration;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.function.Supplier;

/**
 * Test double with the same observable rules as the PostgreSQL store: per-owner atomic quota and
 * rate checks, the partial unique name index, guarded single-winner updates and lease-style claims.
 * It hands out copies so callers cannot mutate stored rows without going through the store.
 *
 * @author stephen
 */
class InMemorySpeechVoiceStore implements SpeechVoiceStore {
    static PgSpeechVoiceRow copy(PgSpeechVoiceRow source) {
        var row = new PgSpeechVoiceRow();
        row.id = source.id;
        row.ownerUserId = source.ownerUserId;
        row.displayName = source.displayName;
        row.description = source.description;
        row.provider = source.provider;
        row.azureRegion = source.azureRegion;
        row.azureEndpoint = source.azureEndpoint;
        row.azureProjectId = source.azureProjectId;
        row.azureConsentId = source.azureConsentId;
        row.azurePersonalVoiceId = source.azurePersonalVoiceId;
        row.speakerProfileId = source.speakerProfileId;
        row.consentStatus = source.consentStatus;
        row.consentFailureCode = source.consentFailureCode;
        row.consentCleanedAt = source.consentCleanedAt;
        row.baseModel = source.baseModel;
        row.locale = source.locale;
        row.voiceTalentName = source.voiceTalentName;
        row.companyName = source.companyName;
        row.sampleCount = source.sampleCount;
        row.sampleTotalBytes = source.sampleTotalBytes;
        row.status = source.status;
        row.failureCode = source.failureCode;
        row.failureMessage = source.failureMessage;
        row.lastRefreshedAt = source.lastRefreshedAt;
        row.createdAt = source.createdAt;
        row.updatedAt = source.updatedAt;
        row.deletedAt = source.deletedAt;
        return row;
    }

    private static boolean nameTaken(PgSpeechVoiceRow row, String ownerUserId, String displayName) {
        return row.deletedAt == null && row.status != SpeechVoiceStatus.FAILED && row.ownerUserId.equals(ownerUserId)
                && row.displayName.equalsIgnoreCase(displayName);
    }

    private final Object lock = new Object();
    private final Map<String, PgSpeechVoiceRow> rows = new LinkedHashMap<>();
    private final Supplier<ZonedDateTime> clock;
    private int claimCalls;

    InMemorySpeechVoiceStore(Supplier<ZonedDateTime> clock) {
        this.clock = clock;
    }

    void seed(PgSpeechVoiceRow row) {
        synchronized (lock) {
            rows.put(row.id, copy(row));
        }
    }

    int size() {
        synchronized (lock) {
            return rows.size();
        }
    }

    int claimCalls() {
        synchronized (lock) {
            return claimCalls;
        }
    }

    @Override
    public Optional<PgSpeechVoiceRow> get(String id) {
        synchronized (lock) {
            return Optional.ofNullable(rows.get(id)).map(InMemorySpeechVoiceStore::copy);
        }
    }

    @Override
    public Optional<PgSpeechVoiceRow> findActiveByName(String ownerUserId, String displayName) {
        synchronized (lock) {
            return rows.values().stream().filter(row -> nameTaken(row, ownerUserId, displayName)).findFirst().map(InMemorySpeechVoiceStore::copy);
        }
    }

    @Override
    public InsertOutcome insert(PgSpeechVoiceRow row, int maxActive, int maxCreationsPerHour) {
        synchronized (lock) {
            var owned = rows.values().stream().filter(existing -> existing.ownerUserId.equals(row.ownerUserId)).toList();
            var active = owned.stream().filter(existing -> existing.deletedAt == null && (existing.status == SpeechVoiceStatus.CREATING_CONSENT
                    || existing.status == SpeechVoiceStatus.CREATING_VOICE || existing.status == SpeechVoiceStatus.READY)).count();
            if (maxActive > 0 && active >= maxActive) return InsertOutcome.QUOTA_EXCEEDED;
            var cutoff = clock.get().minusHours(1);
            if (maxCreationsPerHour > 0 && owned.stream().filter(existing -> existing.createdAt.isAfter(cutoff)).count() >= maxCreationsPerHour) {
                return InsertOutcome.RATE_LIMITED;
            }
            if (rows.values().stream().anyMatch(existing -> nameTaken(existing, row.ownerUserId, row.displayName))) return InsertOutcome.NAME_DUPLICATE;
            rows.put(row.id, copy(row));
            return InsertOutcome.INSERTED;
        }
    }

    @Override
    public List<PgSpeechVoiceRow> list(String ownerUserId, SpeechVoiceStatus status, int limit) {
        synchronized (lock) {
            return rows.values().stream()
                    .filter(row -> row.deletedAt == null && (ownerUserId == null || ownerUserId.equals(row.ownerUserId))
                            && (status == null || status == row.status))
                    .sorted(Comparator.comparing((PgSpeechVoiceRow row) -> row.createdAt).reversed())
                    .limit(limit).map(InMemorySpeechVoiceStore::copy).toList();
        }
    }

    @Override
    public boolean updateIf(String id, Predicate<PgSpeechVoiceRow> guard, Consumer<PgSpeechVoiceRow> mutator) {
        synchronized (lock) {
            var row = rows.get(id);
            if (row == null || !guard.test(row)) return false;
            mutator.accept(row);
            return true;
        }
    }

    @Override
    public boolean claimRefresh(String id, Duration throttle) {
        synchronized (lock) {
            var row = rows.get(id);
            if (row == null) return false;
            var now = clock.get();
            if (row.lastRefreshedAt != null && !row.lastRefreshedAt.isBefore(now.minus(throttle))) return false;
            row.lastRefreshedAt = now;
            return true;
        }
    }

    @Override
    public List<PgSpeechVoiceRow> claimStale(SpeechVoiceStatus status, Duration updatedBefore, Duration refreshedBefore, int limit) {
        synchronized (lock) {
            claimCalls++;
            var now = clock.get();
            var claimed = new ArrayList<PgSpeechVoiceRow>();
            for (var row : rows.values()) {
                if (claimed.size() >= limit) break;
                var refreshed = row.lastRefreshedAt == null ? row.createdAt : row.lastRefreshedAt;
                if (row.deletedAt == null && row.status == status && row.updatedAt.isBefore(now.minus(updatedBefore))
                        && refreshed.isBefore(now.minus(refreshedBefore))) {
                    row.lastRefreshedAt = now;
                    claimed.add(copy(row));
                }
            }
            return claimed;
        }
    }

    @Override
    public List<PgSpeechVoiceRow> claimFailedConsentCleanup(Duration refreshedBefore, int limit) {
        synchronized (lock) {
            var now = clock.get();
            var claimed = new ArrayList<PgSpeechVoiceRow>();
            for (var row : rows.values()) {
                if (claimed.size() >= limit) break;
                var refreshed = row.lastRefreshedAt == null ? row.createdAt : row.lastRefreshedAt;
                if (row.deletedAt == null && row.status == SpeechVoiceStatus.FAILED && row.consentCleanedAt == null
                        && refreshed.isBefore(now.minus(refreshedBefore))) {
                    row.lastRefreshedAt = now;
                    claimed.add(copy(row));
                }
            }
            return claimed;
        }
    }

    @Override
    public int anonymizeDeleted(Duration deletedBefore, int limit) {
        synchronized (lock) {
            var cutoff = clock.get().minus(deletedBefore);
            int changed = 0;
            for (var row : rows.values()) {
                if (changed >= limit) break;
                if (row.status == SpeechVoiceStatus.DELETED && row.deletedAt != null && row.deletedAt.isBefore(cutoff)
                        && (!row.voiceTalentName.isEmpty() || !row.companyName.isEmpty())) {
                    row.voiceTalentName = "";
                    row.companyName = "";
                    changed++;
                }
            }
            return changed;
        }
    }
}
