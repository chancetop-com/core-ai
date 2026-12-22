package ai.core.server.async;

import ai.core.api.server.async.AsyncInvocationStatus;
import ai.core.api.server.async.AsyncNotifyMode;
import ai.core.api.server.async.AsyncTargetType;
import ai.core.server.domain.AgentRun;
import ai.core.server.domain.RunStatus;
import ai.core.server.domain.TriggerType;
import ai.core.server.run.AgentRunQuery;
import ai.core.server.run.PgAgentRunCountRow;
import ai.core.server.run.PgAgentRunRow;
import ai.core.server.run.PgAgentRunStore;
import core.framework.internal.db.DatabaseImpl;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.time.ZonedDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Real PostgreSQL integration tests verifying Flyway V72 DDL, parameterized runtime SQL,
 * {@code FOR UPDATE SKIP LOCKED} leasing, epoch fencing, outbox deduplication, and stale-run
 * cleanup exclusion.
 *
 * @author xander
 */
@EnabledIfEnvironmentVariable(named = "CORE_AI_PG_TEST_URL", matches = ".+")
@SuppressFBWarnings("REC_CATCH_EXCEPTION")
class PgAsyncInvocationStoreTest {
    private static final DatabaseImpl DATABASE = database();

    private static DatabaseImpl database() {
        var database = new DatabaseImpl("async-invocation-test");
        database.url(System.getenv("CORE_AI_PG_TEST_URL"));
        database.user = System.getenv().getOrDefault("CORE_AI_PG_TEST_USER", "core_ai");
        database.password = System.getenv().getOrDefault("CORE_AI_PG_TEST_PASSWORD", "core_ai");
        database.view(PgAsyncInvocationRow.class);
        database.view(PgAsyncCountRow.class);
        database.view(PgAsyncStringRow.class);
        database.view(PgAsyncOutboxRow.class);
        database.view(PgAsyncKafkaControlRow.class);
        database.view(PgAsyncKafkaPodRow.class);
        database.view(PgAsyncInboxRow.class);
        database.view(PgAgentRunRow.class);
        database.view(PgAgentRunCountRow.class);
        applySchema();
        return database;
    }

    private static void applySchema() {
        try (var connection = DriverManager.getConnection(
                System.getenv("CORE_AI_PG_TEST_URL"),
                System.getenv().getOrDefault("CORE_AI_PG_TEST_USER", "core_ai"),
                System.getenv().getOrDefault("CORE_AI_PG_TEST_PASSWORD", "core_ai"));
             var statement = connection.createStatement()) {
            statement.execute("CREATE SCHEMA IF NOT EXISTS app");
            statement.execute("CREATE TABLE IF NOT EXISTS app.agent_runs ("
                    + "id text PRIMARY KEY, agent_id text NOT NULL, user_id text NOT NULL, triggered_by text NOT NULL, "
                    + "status text NOT NULL, schedule_id text, trace_id text, started_at timestamptz NOT NULL, "
                    + "queued_at timestamptz, completed_at timestamptz, has_artifacts boolean NOT NULL DEFAULT false, "
                    + "output text, error text, data jsonb NOT NULL)");
            var migrationPath = Path.of("../core-ai-server/src/main/resources/db/migration/V72__async_invocations_and_kafka.sql");
            if (!Files.exists(migrationPath)) {
                migrationPath = Path.of("core-ai-server/src/main/resources/db/migration/V72__async_invocations_and_kafka.sql");
            }
            statement.execute(Files.readString(migrationPath));
            var eventMigrationPath = Path.of("../core-ai-server/src/main/resources/db/migration/V77__agent_event_subscription.sql");
            if (!Files.exists(eventMigrationPath)) {
                eventMigrationPath = Path.of("core-ai-server/src/main/resources/db/migration/V77__agent_event_subscription.sql");
            }
            statement.execute(Files.readString(eventMigrationPath));
            statement.execute(Files.readString(eventMigrationPath.resolveSibling("V79__headless_agent_harness.sql")));
        } catch (Exception e) {
            throw new IllegalStateException("failed to apply V72 async test schema", e);
        }
    }

    @AfterAll
    static void closeDatabase() {
        DATABASE.execute("DELETE FROM app.async_outbox");
        DATABASE.execute("DELETE FROM app.async_inbox");
        DATABASE.execute("DELETE FROM app.async_kafka_pod");
        DATABASE.execute("DELETE FROM app.async_config_audit");
        DATABASE.execute("DELETE FROM app.async_invocation");
        DATABASE.execute("DELETE FROM app.agent_runs");
        DATABASE.close();
    }

    @BeforeEach
    void cleanTables() {
        DATABASE.execute("DELETE FROM app.async_outbox");
        DATABASE.execute("DELETE FROM app.async_inbox");
        DATABASE.execute("DELETE FROM app.async_kafka_pod");
        DATABASE.execute("DELETE FROM app.async_config_audit");
        DATABASE.execute("DELETE FROM app.async_invocation");
        DATABASE.execute("DELETE FROM app.agent_runs");
        DATABASE.execute("UPDATE app.async_kafka_control SET revision = 0, enabled = false, inbound_enabled = false, "
                + "outbound_enabled = true, cluster_id = NULL, bootstrap_servers = NULL, sasl_password_enc = NULL "
                + "WHERE singleton = 1");
    }

    @Test
    void controlDefaultsAndIdempotentInsertAndOutboxDedupe() {
        var runStore = runStore();
        var store = invocationStore();
        var outboxStore = outboxStore();
        var controlStore = controlStore();

        var control = controlStore.get();
        assertEquals(Boolean.FALSE, control.enabled);
        assertEquals(200, control.maxPendingPerBiz());

        runStore.insert(run("run-1"));
        var inv = queuedInvocation("inv-1", "run-1", "api:biz-1", "req-1");
        assertTrue(store.insertIfAbsent(inv));
        assertFalse(store.insertIfAbsent(queuedInvocation("inv-dup", "run-1", "api:biz-1", "req-1")));
        assertEquals(1L, store.countQueuedByBusiness("api:biz-1"));
        assertEquals(List.of("api:biz-1"), store.findReadyBusinessIds(10));

        var outbox = AsyncViewMapper.buildOutboxEvent(inv, AsyncViewMapper.EVENT_RUN_TERMINAL, 2, ZonedDateTime.now());
        assertTrue(outboxStore.insertIfAbsent(outbox));
        assertFalse(outboxStore.insertIfAbsent(outbox));
        assertEquals("PENDING", outboxStore.findLatestStateByInvocationId(inv.id).orElseThrow());
    }

    @Test
    void claimRenewCancelAndEpochFencingLifecycle() {
        var runStore = runStore();
        var store = invocationStore();

        runStore.insert(run("run-2"));
        assertTrue(store.insertIfAbsent(queuedInvocation("inv-2", "run-2", "api:biz-1", "req-2")));

        var claimed = store.claimNextForBusiness("api:biz-1", "pod-a", 60).orElseThrow();
        assertEquals(AsyncInvocationStatus.LEASED, claimed.state);
        assertEquals(1L, claimed.epoch);
        assertEquals(1, claimed.attempts);
        assertEquals(1L, store.countInflightByBusiness("api:biz-1"));

        assertTrue(store.markRunning(claimed.id, "pod-a", claimed.epoch, 60, ZonedDateTime.now()));
        assertEquals(AsyncInvocationStore.LeaseRenewalResult.RENEWED,
                store.renewLease(claimed.id, "pod-a", claimed.epoch, 60));

        assertTrue(store.requestCancelActive(claimed.id, ZonedDateTime.now()));
        assertEquals(AsyncInvocationStore.LeaseRenewalResult.CANCEL_REQUESTED,
                store.renewLease(claimed.id, "pod-a", claimed.epoch, 60));

        var stale = store.findById(claimed.id).orElseThrow();
        stale.epoch = 999L;
        stale.state = AsyncInvocationStatus.SUCCEEDED;
        stale.finishedAt = ZonedDateTime.now();
        assertFalse(store.finalizeWithEpoch(stale));

        claimed.state = AsyncInvocationStatus.CANCELLED;
        claimed.finishedAt = ZonedDateTime.now();
        claimed.errorCode = AsyncErrorCodes.CANCELLED;
        claimed.errorMessage = "cancelled";
        assertTrue(store.finalizeWithEpoch(claimed));

        var stored = store.findByRunId("run-2").orElseThrow();
        assertEquals(AsyncInvocationStatus.CANCELLED, stored.state);
        assertNull(stored.ownerInstance);
        assertNull(stored.leaseUntil);
        assertNull(stored.dispatchPayload);
    }

    @Test
    void staleRunQueryExcludesManagedAsyncRuns() {
        var runStore = runStore();
        var store = invocationStore();

        runStore.insert(run("run-managed"));
        runStore.insert(run("run-legacy"));
        store.insertIfAbsent(queuedInvocation("inv-m", "run-managed", "api:biz-1", "req-m"));

        var query = new AgentRunQuery();
        query.statuses = List.of(RunStatus.PENDING, RunStatus.RUNNING);
        query.excludeManagedAsync = true;
        var found = runStore.find(query);

        assertEquals(1, found.size());
        assertEquals("run-legacy", found.getFirst().id);
    }

    @Test
    void expiredLeasedRequeuesAndExpiredQueuedDeadlineTimesOut() {
        var runStore = runStore();
        var store = invocationStore();

        runStore.insert(run("run-lease"));
        var invLease = queuedInvocation("inv-lease", "run-lease", "api:biz-1", "req-lease");
        store.insertIfAbsent(invLease);
        var claimed = store.claimNextForBusiness("api:biz-1", "pod-dead", -5).orElseThrow();

        var expired = store.findExpiredLeases(10);
        assertEquals(1, expired.size());
        assertTrue(store.requeueExpiredLeased(claimed.id, claimed.epoch));
        assertEquals(AsyncInvocationStatus.QUEUED, store.findById(claimed.id).orElseThrow().state);

        runStore.insert(run("run-deadline"));
        var invDeadline = queuedInvocation("inv-deadline", "run-deadline", "api:biz-1", "req-deadline");
        invDeadline.deadlineAt = ZonedDateTime.now().minusSeconds(5);
        store.insertIfAbsent(invDeadline);

        assertEquals(1, store.findExpiredQueuedPastDeadline(10).size());
        assertTrue(store.expireQueuedDeadline("inv-deadline", ZonedDateTime.now()));
        assertEquals(AsyncInvocationStatus.TIMED_OUT, store.findById("inv-deadline").orElseThrow().state);
    }

    @Test
    void kafkaControlCasAndPodHeartbeats() {
        var controlStore = controlStore();
        var podStore = podStore();

        var next = AsyncKafkaControl.defaults();
        next.enabled = Boolean.TRUE;
        next.inboundEnabled = Boolean.TRUE;
        next.outboundEnabled = Boolean.TRUE;
        next.bootstrapServers = "kafka:9092";
        next.requestTopic = "core-ai.dev.async.requests";
        next.resultTopic = "core-ai.dev.async.results";
        var audit = new AsyncKafkaControlStore.AuditEntry("admin-1", "CONFIG_UPDATE", "{\"enabled\":true}");
        assertTrue(controlStore.updateWithRevision(0L, next, audit));
        assertFalse(controlStore.updateWithRevision(0L, next, audit));
        controlStore.lockClusterIdIfUnset("cluster-dev-1");
        assertEquals("cluster-dev-1", controlStore.get().clusterId);
        assertEquals(1L, controlStore.get().revision);

        var pod = new AsyncKafkaPodStatus();
        pod.podInstance = "pod-a";
        pod.desiredRevision = 1L;
        pod.appliedRevision = 1L;
        pod.inboundPhase = "RUNNING";
        pod.outboundPhase = "RUNNING";
        podStore.upsertHeartbeat(pod);
        assertEquals(1, podStore.listActive(30).size());
        podStore.delete("pod-a");
        assertEquals(0, podStore.listActive(30).size());
    }

    @Test
    void outboxDeliveryRedriveAndInboxQuarantine() {
        var outboxStore = outboxStore();
        var inboxStore = inboxStore();

        var inv = queuedInvocation("inv-o", "run-o", "api:biz-1", "req-o");
        var outbox = AsyncViewMapper.buildOutboxEvent(inv, AsyncViewMapper.EVENT_RUN_TERMINAL, 2, ZonedDateTime.now());
        assertTrue(outboxStore.insertIfAbsent(outbox));
        assertEquals(1L, outboxStore.countByState(AsyncOutboxStore.STATE_PENDING));
        assertTrue(outboxStore.oldestPendingAgeSeconds().isPresent());
        var claimed = outboxStore.claimPending("pod-a", 30, 10);
        assertEquals(1, claimed.size());
        assertTrue(outboxStore.markBlocked(claimed.getFirst().eventId, claimed.getFirst().epoch, "KAFKA_TIMEOUT"));
        assertEquals(1, outboxStore.listBlocked(10).size());
        assertEquals(1, outboxStore.redriveByEventIds(List.of(claimed.getFirst().eventId)));
        var reclaimed = outboxStore.claimPending("pod-a", 30, 10);
        assertTrue(outboxStore.markSent(reclaimed.getFirst().eventId, reclaimed.getFirst().epoch, 0, 99L, ZonedDateTime.now()));
        assertEquals(1L, outboxStore.countByState(AsyncOutboxStore.STATE_SENT));

        var bad = new AsyncInboxRecord();
        bad.clusterId = "cluster-dev-1";
        bad.topicName = "core-ai.dev.async.requests";
        bad.partitionNo = 0;
        bad.recordOffset = 7L;
        bad.disposition = PgAsyncInboxStore.DISPOSITION_QUARANTINED;
        bad.safeErrorCode = "MALFORMED_JSON";
        bad.payloadPreview = "{bad";
        assertTrue(inboxStore.insertIfAbsent(bad));
        assertFalse(inboxStore.insertIfAbsent(bad));
        assertTrue(inboxStore.exists("cluster-dev-1", "core-ai.dev.async.requests", 0, 7L));
        assertEquals(1L, inboxStore.countQuarantined());
        assertEquals(1, inboxStore.listQuarantined(10).size());
    }

    private PgAsyncKafkaPodStore podStore() {
        var store = new PgAsyncKafkaPodStore();
        store.database = DATABASE;
        return store;
    }

    private PgAsyncInboxStore inboxStore() {
        var store = new PgAsyncInboxStore();
        store.database = DATABASE;
        return store;
    }

    private PgAsyncInvocationStore invocationStore() {
        var store = new PgAsyncInvocationStore();
        store.database = DATABASE;
        return store;
    }

    private PgAsyncOutboxStore outboxStore() {
        var store = new PgAsyncOutboxStore();
        store.database = DATABASE;
        return store;
    }

    private PgAsyncKafkaControlStore controlStore() {
        var store = new PgAsyncKafkaControlStore();
        store.database = DATABASE;
        return store;
    }

    private PgAgentRunStore runStore() {
        var store = new PgAgentRunStore();
        store.database = DATABASE;
        return store;
    }

    private AgentRun run(String id) {
        var run = new AgentRun();
        run.id = id;
        run.agentId = "agent-1";
        run.userId = "api:biz-1";
        run.triggeredBy = TriggerType.API;
        run.status = RunStatus.PENDING;
        run.startedAt = ZonedDateTime.now().minusHours(1);
        return run;
    }

    private AsyncInvocation queuedInvocation(String id, String runId, String businessId, String requestId) {
        var inv = new AsyncInvocation();
        inv.id = id;
        inv.businessUserId = businessId;
        inv.effectiveUserId = businessId;
        inv.source = AsyncAdmissionService.SOURCE_HTTP;
        inv.requestId = requestId;
        inv.requestHash = "hash-" + requestId;
        inv.correlationId = "order-1";
        inv.targetType = AsyncTargetType.AGENT;
        inv.targetId = "agent-1";
        inv.notifyMode = AsyncNotifyMode.KAFKA;
        inv.resultTopic = "core-ai.dev.async.results";
        inv.runId = runId;
        inv.state = AsyncInvocationStatus.QUEUED;
        inv.stateVersion = 1;
        inv.epoch = 0L;
        inv.attempts = 0;
        inv.dispatchPayload = "{\"input\":\"hello\"}";
        inv.metadataJson = "{\"env\":\"dev\"}";
        inv.createdAt = ZonedDateTime.now();
        return inv;
    }
}
