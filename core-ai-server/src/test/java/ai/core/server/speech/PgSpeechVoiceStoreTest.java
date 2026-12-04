package ai.core.server.speech;

import core.framework.internal.db.DatabaseImpl;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.time.Duration;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Runs the real V69 migration and the store SQL against PostgreSQL; enabled only when
 * {@code CORE_AI_PG_TEST_URL} points at a disposable test database.
 *
 * @author stephen
 */
@EnabledIfEnvironmentVariable(named = "CORE_AI_PG_TEST_URL", matches = ".+")
@SuppressFBWarnings("REC_CATCH_EXCEPTION")
class PgSpeechVoiceStoreTest {
    private static final DatabaseImpl DATABASE = database();

    private static DatabaseImpl database() {
        var database = new DatabaseImpl("speech-voice-test");
        database.url(System.getenv("CORE_AI_PG_TEST_URL"));
        database.user = user();
        database.password = password();
        database.view(PgSpeechVoiceRow.class);
        database.view(PgSpeechVoiceCountRow.class);
        createTable();
        return database;
    }

    private static String user() {
        return System.getenv().getOrDefault("CORE_AI_PG_TEST_USER", "core_ai");
    }

    private static String password() {
        return System.getenv().getOrDefault("CORE_AI_PG_TEST_PASSWORD", "core_ai");
    }

    private static void createTable() {
        try (var connection = DriverManager.getConnection(System.getenv("CORE_AI_PG_TEST_URL"), user(), password());
             var statement = connection.createStatement()) {
            statement.execute("CREATE SCHEMA IF NOT EXISTS app");
            statement.execute(Files.readString(Path.of("..", "core-ai-server-db-migration", "src", "main", "resources", "db", "migration",
                    "V69__speech_voices.sql")));
        } catch (Exception e) {
            throw new IllegalStateException("failed to apply the speech voices migration", e);
        }
    }

    @AfterAll
    static void closeDatabase() {
        DATABASE.close();
    }

    private PgSpeechVoiceStore store;

    @BeforeEach
    void setUp() {
        store = new PgSpeechVoiceStore();
        store.database = DATABASE;
        DATABASE.execute("DELETE FROM app.speech_voices");
    }

    @Test
    void roundTripsEveryColumnIncludingEnums() {
        var row = row("vp_1", "u1", "Stephen");
        row.consentStatus = SpeechVoiceConsentStatus.RUNNING;
        row.speakerProfileId = "spk-1";

        assertEquals(SpeechVoiceStore.InsertOutcome.INSERTED, store.insert(row, 5, 5));

        var loaded = store.get("vp_1").orElseThrow();
        assertEquals(SpeechVoiceStatus.CREATING_CONSENT, loaded.status);
        assertEquals(SpeechVoiceConsentStatus.RUNNING, loaded.consentStatus);
        assertEquals("spk-1", loaded.speakerProfileId);
        assertEquals(10L, loaded.sampleTotalBytes);
        assertEquals(1, loaded.sampleCount);
        assertNull(loaded.deletedAt);
        assertEquals(1, store.list("u1", SpeechVoiceStatus.CREATING_CONSENT, 10).size());
        assertEquals(0, store.list("u1", SpeechVoiceStatus.READY, 10).size());
        assertEquals(0, store.list("u2", null, 10).size());
        assertEquals(1, store.list(null, null, 10).size());
    }

    @Test
    void theUniqueIndexRejectsAnActiveDuplicateNameButNotFailedOrDeletedOnes() {
        assertEquals(SpeechVoiceStore.InsertOutcome.INSERTED, store.insert(row("vp_1", "u1", "Stephen"), 5, 5));
        assertEquals(SpeechVoiceStore.InsertOutcome.NAME_DUPLICATE, store.insert(row("vp_2", "u1", "stephen"), 5, 5));
        assertEquals(SpeechVoiceStore.InsertOutcome.INSERTED, store.insert(row("vp_3", "u2", "Stephen"), 5, 5));
        assertEquals("vp_1", store.findActiveByName("u1", "STEPHEN").orElseThrow().id);

        store.updateIf("vp_1", current -> true, current -> current.status = SpeechVoiceStatus.FAILED);
        assertEquals(SpeechVoiceStore.InsertOutcome.INSERTED, store.insert(row("vp_4", "u1", "stephen"), 5, 5));
        store.updateIf("vp_4", current -> true, current -> {
            current.status = SpeechVoiceStatus.DELETED;
            current.deletedAt = ZonedDateTime.now();
        });
        assertEquals(SpeechVoiceStore.InsertOutcome.INSERTED, store.insert(row("vp_5", "u1", "stephen"), 5, 5));
    }

    @Test
    void sixConcurrentInsertsOnlyFiveFitTheQuotaBecauseTheCountAndInsertAreOneTransaction() throws Exception {
        var start = new CountDownLatch(1);
        var outcomes = new ConcurrentLinkedQueue<SpeechVoiceStore.InsertOutcome>();
        var threads = new ArrayList<Thread>();
        for (int i = 0; i < 6; i++) {
            var id = "vp_q" + i;
            threads.add(new Thread(() -> {
                try {
                    start.await();
                    outcomes.add(store.insert(row(id, "u1", "name-" + id), 5, 0));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }));
        }
        threads.forEach(Thread::start);
        start.countDown();
        for (var thread : threads) thread.join(30_000);
        assertEquals(5, outcomes.stream().filter(outcome -> outcome == SpeechVoiceStore.InsertOutcome.INSERTED).count());
        assertEquals(1, outcomes.stream().filter(outcome -> outcome == SpeechVoiceStore.InsertOutcome.QUOTA_EXCEEDED).count());
    }

    @Test
    void failedAndDeletedRowsFreeTheQuotaAndCreationsAreRateLimitedPerHour() {
        assertEquals(SpeechVoiceStore.InsertOutcome.INSERTED, store.insert(row("vp_1", "u1", "a"), 2, 3));
        assertEquals(SpeechVoiceStore.InsertOutcome.INSERTED, store.insert(row("vp_2", "u1", "b"), 2, 3));
        assertEquals(SpeechVoiceStore.InsertOutcome.QUOTA_EXCEEDED, store.insert(row("vp_3", "u1", "c"), 2, 3));
        store.updateIf("vp_1", current -> true, current -> current.status = SpeechVoiceStatus.FAILED);
        assertEquals(SpeechVoiceStore.InsertOutcome.INSERTED, store.insert(row("vp_3", "u1", "c"), 2, 3));
        assertEquals(SpeechVoiceStore.InsertOutcome.RATE_LIMITED, store.insert(row("vp_4", "u1", "d"), 5, 3));
    }

    @Test
    void aGuardedUpdateHasASingleWinner() throws Exception {
        store.insert(row("vp_1", "u1", "a"), 5, 5);
        var start = new CountDownLatch(1);
        var winners = new ConcurrentLinkedQueue<Boolean>();
        var threads = new ArrayList<Thread>();
        for (int i = 0; i < 4; i++) {
            threads.add(new Thread(() -> {
                try {
                    start.await();
                    winners.add(store.updateIf("vp_1", current -> current.status == SpeechVoiceStatus.CREATING_CONSENT,
                            current -> current.status = SpeechVoiceStatus.DELETING));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }));
        }
        threads.forEach(Thread::start);
        start.countDown();
        for (var thread : threads) thread.join(30_000);
        assertEquals(1, winners.stream().filter(Boolean::booleanValue).count());
        assertEquals(SpeechVoiceStatus.DELETING, store.get("vp_1").orElseThrow().status);
        assertFalse(store.updateIf("missing", current -> true, current -> current.status = SpeechVoiceStatus.READY));
    }

    @Test
    void refreshClaimsAreThrottled() {
        store.insert(row("vp_1", "u1", "a"), 5, 5);
        DATABASE.execute("UPDATE app.speech_voices SET last_refreshed_at = NULL");

        assertTrue(store.claimRefresh("vp_1", Duration.ofSeconds(5)));
        assertFalse(store.claimRefresh("vp_1", Duration.ofSeconds(5)));
    }

    @Test
    void claimsSkipRowsLockedByAnotherTransactionAndLeaseTheOnesTheyTake() throws Exception {
        var stale = row("vp_stale", "u1", "stale");
        stale.status = SpeechVoiceStatus.CREATING_VOICE;
        stale.createdAt = ZonedDateTime.now().minusMinutes(30);
        stale.updatedAt = stale.createdAt;
        store.insert(stale, 5, 0);
        var fresh = row("vp_fresh", "u1", "fresh");
        fresh.status = SpeechVoiceStatus.CREATING_VOICE;
        store.insert(fresh, 5, 0);
        var locked = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var holder = new Thread(() -> store.updateIf("vp_stale", current -> true, current -> {
            locked.countDown();
            try {
                release.await(20, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }));
        holder.start();
        assertTrue(locked.await(20, TimeUnit.SECONDS));

        var whileLocked = store.claimStale(SpeechVoiceStatus.CREATING_VOICE, Duration.ZERO, Duration.ofMinutes(10), 20);

        assertEquals(List.of(), whileLocked.stream().map(row -> row.id).toList());
        release.countDown();
        holder.join(20_000);
        var claimed = store.claimStale(SpeechVoiceStatus.CREATING_VOICE, Duration.ZERO, Duration.ofMinutes(10), 20);
        assertEquals(List.of("vp_stale"), claimed.stream().map(row -> row.id).toList());
        assertEquals(List.of(), store.claimStale(SpeechVoiceStatus.CREATING_VOICE, Duration.ZERO, Duration.ofMinutes(10), 20));
    }

    @Test
    void claimsFailedConsentCleanupAndAnonymizesLongDeletedRows() {
        var failed = row("vp_failed", "u1", "failed");
        failed.status = SpeechVoiceStatus.FAILED;
        failed.consentStatus = SpeechVoiceConsentStatus.FAILED;
        failed.createdAt = ZonedDateTime.now().minusMinutes(30);
        failed.updatedAt = failed.createdAt;
        store.insert(failed, 5, 0);
        var succeeded = row("vp_succeeded", "u1", "succeeded");
        succeeded.status = SpeechVoiceStatus.FAILED;
        succeeded.consentStatus = SpeechVoiceConsentStatus.SUCCEEDED;
        succeeded.createdAt = failed.createdAt;
        succeeded.updatedAt = failed.createdAt;
        store.insert(succeeded, 5, 0);
        assertEquals(Set.of("vp_failed", "vp_succeeded"), new HashSet<>(store.claimFailedConsentCleanup(Duration.ofMinutes(10), 20).stream().map(row -> row.id).toList()));
        assertEquals(0, store.claimFailedConsentCleanup(Duration.ofMinutes(10), 20).size());

        var ancient = row("vp_ancient", "u1", "ancient");
        ancient.status = SpeechVoiceStatus.DELETED;
        ancient.deletedAt = ZonedDateTime.now().minusDays(181);
        store.insert(ancient, 5, 0);
        var recent = row("vp_recent", "u1", "recent");
        recent.status = SpeechVoiceStatus.DELETED;
        recent.deletedAt = ZonedDateTime.now().minusDays(1);
        store.insert(recent, 5, 0);

        assertEquals(1, store.anonymizeDeleted(Duration.ofDays(180), 20));
        assertEquals("", store.get("vp_ancient").orElseThrow().voiceTalentName);
        assertEquals("Stephen", store.get("vp_recent").orElseThrow().voiceTalentName);
        assertEquals(0, store.anonymizeDeleted(Duration.ofDays(180), 20));
    }

    private PgSpeechVoiceRow row(String id, String owner, String name) {
        var now = ZonedDateTime.now();
        var row = new PgSpeechVoiceRow();
        row.id = id;
        row.ownerUserId = owner;
        row.displayName = name;
        row.provider = SpeechVoiceService.PROVIDER;
        row.azureRegion = "eastus2";
        row.azureEndpoint = "https://res.cognitiveservices.azure.com";
        row.azureProjectId = "core-ai-personal-voice";
        row.azureConsentId = id.replace('_', '-') + "-consent";
        row.consentStatus = SpeechVoiceConsentStatus.NOT_STARTED;
        row.baseModel = "MAI-Voice-2";
        row.locale = "zh-CN";
        row.voiceTalentName = "Stephen";
        row.companyName = "ChanceTop";
        row.sampleCount = 1;
        row.sampleTotalBytes = 10L;
        row.status = SpeechVoiceStatus.CREATING_CONSENT;
        row.createdAt = now;
        row.updatedAt = now;
        return row;
    }
}
