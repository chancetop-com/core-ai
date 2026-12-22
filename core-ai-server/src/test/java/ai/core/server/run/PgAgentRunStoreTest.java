package ai.core.server.run;

import ai.core.server.domain.AgentRun;
import ai.core.server.domain.AgentRunArtifact;
import ai.core.server.domain.OutcomeEvaluationRecord;
import ai.core.server.domain.OutcomeGuardStatus;
import ai.core.server.domain.RunStatus;
import ai.core.server.domain.StageLatenciesRecord;
import ai.core.server.domain.TokenUsage;
import ai.core.server.domain.TriggerType;
import core.framework.internal.db.DatabaseImpl;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * @author stephen
 */
@EnabledIfEnvironmentVariable(named = "CORE_AI_PG_TEST_URL", matches = ".+")
class PgAgentRunStoreTest {
    private static final DatabaseImpl DATABASE = Schema.database("agent-run-test");

    @AfterAll
    static void closeDatabase() {
        DATABASE.close();
    }

    @BeforeEach
    void clearTable() {
        DATABASE.execute("DELETE FROM app.agent_runs");
    }

    @Test
    void insertFindCountAndTraceLink() {
        var store = new PgAgentRunStore();
        store.database = DATABASE;
        var run = run("run-1", RunStatus.RUNNING);
        store.insert(run);

        assertEquals("run-1", store.get("run-1").orElseThrow().id);
        var query = new AgentRunQuery();
        query.agentId = "agent-1";
        query.statuses = List.of(RunStatus.RUNNING, RunStatus.PENDING);
        assertEquals(1, store.count(query));
        assertEquals(1, store.find(query).size());

        assertTrue(store.claimTraceId("run-1", "trace-1"));
        assertFalse(store.claimTraceId("run-1", "trace-2"));
        assertEquals("trace-1", store.get("run-1").orElseThrow().traceId);
    }

    @Test
    void harnessMetricsAndParentLinksSurviveFinalization() {
        var store = new PgAgentRunStore();
        store.database = DATABASE;
        var run = run("run-1", RunStatus.RUNNING);
        run.idempotencyKey = "subscription";
        run.parentRunId = "parent";
        run.parentSessionId = "session";
        run.outcomeEvaluation = new OutcomeEvaluationRecord();
        run.outcomeEvaluation.schemaValid = Boolean.FALSE;
        run.stageLatenciesMs = new StageLatenciesRecord();
        run.stageLatenciesMs.llmMs = 10L;
        run.tokenUsage = new TokenUsage();
        run.tokenUsage.cached = 34L;
        run.costUsd = 0.25;
        run.budgetExhausted = Boolean.FALSE;
        store.insert(run);
        assertFalse(store.get(run.id).orElseThrow().outcomeEvaluation.schemaValid);
        run.outcomeEvaluation.schemaValid = Boolean.TRUE;
        store.replace(run);
        assertTrue(store.get(run.id).orElseThrow().outcomeEvaluation.schemaValid);
        run.status = RunStatus.COMPLETED;
        run.outcomeEvaluation.status = OutcomeGuardStatus.SATISFIED;
        run.stageLatenciesMs.llmMs = 20L;
        run.tokenUsage.cached = 75L;
        run.costUsd = 0.5;
        run.budgetExhausted = Boolean.TRUE;
        assertTrue(store.replaceIfUnfinished(run));
        var stored = store.findByIdempotencyKey("subscription").orElseThrow();
        assertEquals("parent", stored.parentRunId);
        assertEquals("session", stored.parentSessionId);
        assertEquals(OutcomeGuardStatus.SATISFIED, stored.outcomeEvaluation.status);
        assertEquals(20L, stored.stageLatenciesMs.llmMs);
        assertEquals(75L, stored.tokenUsage.cached);
        assertEquals(0.5, stored.costUsd);
        assertTrue(stored.budgetExhausted);
    }

    @Test
    void findStatusesReturnsOnlyExistingRuns() {
        var store = new PgAgentRunStore();
        store.database = DATABASE;
        store.insert(run("run-1", RunStatus.RUNNING));
        store.insert(run("run-2", RunStatus.COMPLETED));

        assertEquals(Map.of("run-1", RunStatus.RUNNING, "run-2", RunStatus.COMPLETED),
            store.findStatuses(List.of("run-1", "run-2", "missing")));
        assertTrue(store.findStatuses(List.of()).isEmpty());
    }

    @Test
    void artifactFilterAndUnfinishedTransitions() {
        var store = new PgAgentRunStore();
        store.database = DATABASE;
        var run = run("run-1", RunStatus.RUNNING);
        run.artifacts = List.of(new AgentRunArtifact());
        store.insert(run);

        var query = new AgentRunQuery();
        query.hasArtifacts = true;
        assertEquals(1, store.find(query).size());

        assertTrue(store.failIfUnfinished("run-1", "interrupted", ZonedDateTime.now()));
        assertFalse(store.failIfUnfinished("run-1", "interrupted", ZonedDateTime.now()));
        assertEquals(RunStatus.FAILED, store.get("run-1").orElseThrow().status);

        var second = run("run-2", RunStatus.RUNNING);
        store.insert(second);
        assertTrue(store.reconcileIfUnfinished("run-2", true, "output", null, ZonedDateTime.now()));
        assertEquals(RunStatus.COMPLETED, store.get("run-2").orElseThrow().status);
        assertEquals("output", store.get("run-2").orElseThrow().output);
    }

    @Test
    void conditionalTransitionsOnlyApplyToUnfinishedRuns() {
        var store = new PgAgentRunStore();
        store.database = DATABASE;
        store.insert(run("run-1", RunStatus.PENDING));

        assertTrue(store.markRunningIfPending("run-1", ZonedDateTime.now()));
        assertFalse(store.markRunningIfPending("run-1", ZonedDateTime.now()));
        assertEquals(RunStatus.RUNNING, store.get("run-1").orElseThrow().status);

        assertTrue(store.cancelIfUnfinished("run-1", ZonedDateTime.now()));
        assertFalse(store.cancelIfUnfinished("run-1", ZonedDateTime.now()));
        var lateCompletion = store.get("run-1").orElseThrow();
        lateCompletion.status = RunStatus.COMPLETED;
        lateCompletion.output = "late output";
        assertFalse(store.replaceIfUnfinished(lateCompletion));
        assertEquals(RunStatus.CANCELLED, store.get("run-1").orElseThrow().status);

        var second = run("run-2", RunStatus.RUNNING);
        store.insert(second);
        second.status = RunStatus.COMPLETED;
        second.output = "done";
        assertTrue(store.replaceIfUnfinished(second));
        assertEquals(RunStatus.COMPLETED, store.get("run-2").orElseThrow().status);
        assertEquals("done", store.get("run-2").orElseThrow().output);
    }

    @Test
    void appendArtifactPreservesCancelledStatusAndConcurrentAppends() {
        var store = new PgAgentRunStore();
        store.database = DATABASE;
        store.insert(run("run-1", RunStatus.RUNNING));
        assertTrue(store.cancelIfUnfinished("run-1", ZonedDateTime.now()));

        var first = artifact("file-1", "a.png");
        var second = artifact("file-2", "b.png");
        assertTrue(store.appendArtifact("run-1", first));
        assertTrue(store.appendArtifact("run-1", second));
        assertFalse(store.appendArtifact("missing", first));

        var stored = store.get("run-1").orElseThrow();
        assertEquals(RunStatus.CANCELLED, stored.status);
        assertEquals(2, stored.artifacts.size());
        assertEquals("file-1", stored.artifacts.get(0).fileId);
        assertEquals("file-2", stored.artifacts.get(1).fileId);

        var secondRun = run("run-2", RunStatus.RUNNING);
        store.insert(secondRun);
        assertTrue(store.appendArtifact("run-2", first));
        secondRun.status = RunStatus.COMPLETED;
        secondRun.output = "done";
        assertTrue(store.replaceIfUnfinished(secondRun));
        var completed = store.get("run-2").orElseThrow();
        assertEquals(RunStatus.COMPLETED, completed.status);
        assertEquals(1, completed.artifacts.size());
        assertEquals("file-1", completed.artifacts.getFirst().fileId);
    }

    @Test
    void nulCharactersInOutputAndTranscriptAreRemoved() {
        var store = new PgAgentRunStore();
        store.database = DATABASE;
        var run = run("run-1", RunStatus.COMPLETED);
        run.output = "a\0b";
        run.transcript = List.of(new ai.core.server.domain.TranscriptEntry());
        run.transcript.getFirst().content = "x\0y";
        store.insert(run);
        assertEquals("ab", store.get("run-1").orElseThrow().output);
        assertEquals("xy", store.get("run-1").orElseThrow().transcript.getFirst().content);
    }

    private AgentRunArtifact artifact(String fileId, String fileName) {
        var artifact = new AgentRunArtifact();
        artifact.fileId = fileId;
        artifact.fileName = fileName;
        artifact.contentType = "image/png";
        artifact.size = 128L;
        artifact.createdAt = ZonedDateTime.now();
        return artifact;
    }

    private AgentRun run(String id, RunStatus status) {
        var run = new AgentRun();
        run.id = id;
        run.agentId = "agent-1";
        run.userId = "user-1";
        run.triggeredBy = TriggerType.MANUAL;
        run.status = status;
        run.startedAt = ZonedDateTime.now();
        return run;
    }

    static final class Schema {
        static DatabaseImpl database(String name) {
            var database = new DatabaseImpl(name);
            database.url(System.getenv("CORE_AI_PG_TEST_URL"));
            database.user = System.getenv().getOrDefault("CORE_AI_PG_TEST_USER", "core_ai");
            database.password = System.getenv().getOrDefault("CORE_AI_PG_TEST_PASSWORD", "core_ai");
            database.view(PgAgentRunRow.class);
            database.view(PgAgentRunCountRow.class);
            database.view(PgAgentRunStatusRow.class);
            database.view(PgAgentRunIdempotencyRow.class);
            createTable();
            return database;
        }

        private static void createTable() {
            try (var connection = DriverManager.getConnection(
                    System.getenv("CORE_AI_PG_TEST_URL"),
                    System.getenv().getOrDefault("CORE_AI_PG_TEST_USER", "core_ai"),
                    System.getenv().getOrDefault("CORE_AI_PG_TEST_PASSWORD", "core_ai"));
                 var statement = connection.createStatement();
                 var migration = PgAgentRunStoreTest.class.getResourceAsStream("/db/migration/V79__headless_agent_harness.sql")) {
                if (migration == null) throw new IllegalStateException("Missing V79 migration");
                statement.execute("CREATE SCHEMA IF NOT EXISTS app");
                statement.execute("CREATE TABLE IF NOT EXISTS app.agent_runs ("
                    + "id text PRIMARY KEY, agent_id text NOT NULL, user_id text NOT NULL, triggered_by text NOT NULL, "
                    + "status text NOT NULL, schedule_id text, trace_id text, started_at timestamptz NOT NULL, "
                    + "queued_at timestamptz, completed_at timestamptz, has_artifacts boolean NOT NULL DEFAULT false, output text, error text, "
                    + "data jsonb NOT NULL)");
                statement.execute("ALTER TABLE app.agent_runs ADD COLUMN IF NOT EXISTS output text");
                statement.execute("ALTER TABLE app.agent_runs ADD COLUMN IF NOT EXISTS error text");
                statement.execute("ALTER TABLE app.agent_runs ADD COLUMN IF NOT EXISTS idempotency_key text");
                statement.execute("ALTER TABLE app.agent_runs ADD COLUMN IF NOT EXISTS parent_run_id text");
                statement.execute("ALTER TABLE app.agent_runs ADD COLUMN IF NOT EXISTS parent_session_id text");
                statement.execute(new String(migration.readAllBytes(), StandardCharsets.UTF_8));
            } catch (SQLException | IOException e) {
                throw new IllegalStateException("failed to initialize agent run test schema", e);
            }
        }

        private Schema() {
        }
    }
}
