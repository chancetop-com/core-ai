package ai.core.server.gateway;

import ai.core.server.domain.MediaJob;
import core.framework.internal.db.DatabaseImpl;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.sql.DriverManager;
import java.time.ZonedDateTime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * @author stephen
 */
@EnabledIfEnvironmentVariable(named = "CORE_AI_PG_TEST_URL", matches = ".+")
@SuppressFBWarnings("REC_CATCH_EXCEPTION")
class PgMediaJobStoreTest {
    private static final DatabaseImpl DATABASE = database();

    private static DatabaseImpl database() {
        var database = new DatabaseImpl("media-job-test");
        database.url(System.getenv("CORE_AI_PG_TEST_URL"));
        database.user = System.getenv().getOrDefault("CORE_AI_PG_TEST_USER", "core_ai");
        database.password = System.getenv().getOrDefault("CORE_AI_PG_TEST_PASSWORD", "core_ai");
        database.view(PgMediaJobRow.class);
        database.view(PgMediaJobCountRow.class);
        database.view(PgMediaUsageBucketRow.class);
        database.view(PgMediaModelUsageRow.class);
        createTable();
        return database;
    }

    private static void createTable() {
        try (var connection = DriverManager.getConnection(
                System.getenv("CORE_AI_PG_TEST_URL"),
                System.getenv().getOrDefault("CORE_AI_PG_TEST_USER", "core_ai"),
                System.getenv().getOrDefault("CORE_AI_PG_TEST_PASSWORD", "core_ai"));
             var statement = connection.createStatement()) {
            statement.execute("CREATE SCHEMA IF NOT EXISTS app");
            statement.execute("CREATE TABLE IF NOT EXISTS app.media_jobs ("
                + "id text PRIMARY KEY, user_id text, session_id text, agent_run_id text, state text, media_type text, "
                + "cost_source text, file_id text, artifact_state text, artifact_attempts integer, "
                + "artifact_claimed_at timestamptz, artifact_next_attempt_at timestamptz, poster_file_id text, poster_attempted_at timestamptz, "
                + "artifact_stored_at timestamptz, updated_at timestamptz, created_at timestamptz, completed_at timestamptz, "
                + "data jsonb NOT NULL)");
            statement.execute("ALTER TABLE app.media_jobs ADD COLUMN IF NOT EXISTS artifact_next_attempt_at timestamptz");
        } catch (Exception e) {
            throw new IllegalStateException("failed to initialize media job test schema", e);
        }
    }

    @AfterAll
    static void closeDatabase() {
        DATABASE.close();
    }

    @BeforeEach
    void clearTable() {
        DATABASE.execute("DELETE FROM app.media_jobs");
    }

    @Test
    void insertListGetAndClaim() {
        var store = new PgMediaJobStore();
        store.database = DATABASE;
        var job = job("video");
        store.insert(job);

        assertEquals("job-1", store.get("job-1").orElseThrow().id);
        assertEquals(1, store.list("video", null, null, 0, 10).total());
        assertEquals(1, store.list("video", null, null, 0, 10).jobs().size());
        assertTrue(store.claimArtifact("job-1"));
        assertFalse(store.claimArtifact("job-1"));

        var stored = store.get("job-1").orElseThrow();
        assertEquals("storing", stored.artifactState);
        assertEquals(1, stored.artifactAttempts);
        assertEquals(job.id, store.findLatestCompleted(null, "user-1", "video").orElseThrow().id);
    }

    @Test
    void replacePersistsMutableFields() {
        var store = new PgMediaJobStore();
        store.database = DATABASE;
        var job = job("image");
        store.insert(job);

        job.fileId = "file-1";
        job.artifactState = "stored";
        job.updatedAt = ZonedDateTime.now();
        store.replace(job);

        var stored = store.get("job-1").orElseThrow();
        assertEquals("file-1", stored.fileId);
        assertEquals("stored", stored.artifactState);
    }

    @Test
    void usageTrendAndModelUsageAggregateCompletedJobs() {
        var store = new PgMediaJobStore();
        store.database = DATABASE;
        var dayStart = ZonedDateTime.parse("2026-12-24T00:00:00Z");
        var dayEnd = ZonedDateTime.parse("2026-12-25T00:00:00Z");
        seedUsageFixture(store, dayStart);

        var daily = store.usageTrend("user-1", dayStart, dayEnd, false);
        assertEquals(1, daily.size());
        assertEquals(1L, daily.get(0).imageJobs());
        assertEquals(2L, daily.get(0).imageCount());
        assertEquals(0.08, daily.get(0).imageCostUsd(), 0.0001);
        assertEquals(0L, daily.get(0).imageUnpricedJobs());
        assertEquals(2L, daily.get(0).videoJobs());
        assertEquals(8.0, daily.get(0).videoSeconds(), 0.0001);
        assertEquals(1L, daily.get(0).videoUnknownDurationJobs());
        assertEquals(0.32, daily.get(0).videoCostUsd(), 0.0001);
        assertEquals(1L, daily.get(0).videoUnpricedJobs());
        assertEquals(2, store.usageTrend("user-1", dayStart, dayEnd, true).size());

        var models = store.modelUsage("user-1", dayStart, dayEnd);
        assertEquals(2, models.size());
        assertEquals("seedance-2", models.get(0).model());
        assertEquals("video", models.get(0).mediaType());
        assertEquals(2L, models.get(0).jobCount());
        assertEquals(8.0, models.get(0).videoSeconds(), 0.0001);
        assertEquals(1L, models.get(0).unknownDurationJobs());
        assertEquals(1L, models.get(0).unpricedJobs());
        assertEquals("gpt-image-1", models.get(1).model());
        assertEquals("image", models.get(1).mediaType());
        assertEquals(2L, models.get(1).imageCount());
    }

    private void seedUsageFixture(PgMediaJobStore store, ZonedDateTime dayStart) {
        var image = completedJob("img-1", "image", "gpt-image-1", dayStart.plusHours(2), 0.08, "gateway_model");
        image.requestedCount = 2;
        image.mediaUnits = 2.0;
        image.mediaUnitType = "image";
        store.insert(image);

        var legacyVideo = completedJob("vid-legacy", null, "seedance-2", dayStart.plusHours(3), 0.32, "upstream");
        legacyVideo.requestedSeconds = 8;
        store.insert(legacyVideo);

        store.insert(completedJob("vid-unpriced", "video", "seedance-2", dayStart.plusHours(3).plusMinutes(10), null, "unavailable"));

        var incomplete = job("video");
        incomplete.id = "vid-incomplete";
        incomplete.createdAt = dayStart.plusHours(4);
        incomplete.completedAt = null;
        incomplete.state = "processing";
        incomplete.requestedSeconds = 10;
        store.insert(incomplete);

        var otherUser = completedJob("img-other", "image", "gpt-image-1", dayStart.plusHours(2), 1.0, "gateway_model");
        otherUser.userId = "user-2";
        store.insert(otherUser);
    }

    private MediaJob completedJob(String id, String mediaType, String model,
                                  ZonedDateTime createdAt, Double costUsd, String costSource) {
        var item = job(mediaType);
        item.id = id;
        item.requestedModel = model;
        item.createdAt = createdAt;
        item.updatedAt = createdAt;
        item.completedAt = createdAt.plusSeconds(5);
        item.costUsd = costUsd;
        item.costSource = costSource;
        return item;
    }

    private MediaJob job(String mediaType) {
        var job = new MediaJob();
        job.id = "job-1";
        job.userId = "user-1";
        job.state = "completed";
        job.mediaType = mediaType;
        job.createdAt = ZonedDateTime.now();
        job.updatedAt = job.createdAt;
        job.completedAt = job.createdAt;
        return job;
    }
}


