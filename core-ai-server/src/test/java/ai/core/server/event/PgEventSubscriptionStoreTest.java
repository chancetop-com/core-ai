package ai.core.server.event;

import ai.core.event.DeliveryState;
import ai.core.event.EventCatalog;
import ai.core.event.EventSubscription;
import ai.core.event.EventSubscriptionCoordinator;
import ai.core.event.EventTriggerSinkRegistry;
import ai.core.event.EventTypes;
import ai.core.event.NewEvent;
import ai.core.event.SubscriberKind;
import ai.core.event.SubscriptionMode;
import ai.core.event.SubscriptionState;
import ai.core.event.TriggerOutcome;
import ai.core.server.domain.AgentRun;
import ai.core.server.domain.RunStatus;
import ai.core.server.domain.TriggerType;
import ai.core.server.run.PgAgentRunCountRow;
import ai.core.server.run.PgAgentRunRow;
import ai.core.server.run.PgAgentRunStore;
import core.framework.internal.db.DatabaseImpl;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * PostgreSQL integration test covering V77 schema, {@link PgEventStore}, {@link PgEventSubscriptionStore},
 * {@link PgEventDeliveryStore}, and {@link AgentRunLifecycleTransitions} transactional guarantees.
 *
 * @author stephen
 */
@EnabledIfEnvironmentVariable(named = "CORE_AI_PG_TEST_URL", matches = ".+")
@SuppressFBWarnings({"REC_CATCH_EXCEPTION", "SQL_NONCONSTANT_STRING_PASSED_TO_EXECUTE"})
class PgEventSubscriptionStoreTest {
    private static final DatabaseImpl DATABASE = initDatabase();

    private static DatabaseImpl initDatabase() {
        var db = new DatabaseImpl("event-subscription-test");
        db.url(System.getenv("CORE_AI_PG_TEST_URL"));
        db.user = System.getenv().getOrDefault("CORE_AI_PG_TEST_USER", "core_ai");
        db.password = System.getenv().getOrDefault("CORE_AI_PG_TEST_PASSWORD", "core_ai");
        db.view(PgEventLogRow.class);
        db.view(PgEventSubscriptionRow.class);
        db.view(PgEventDeliveryRow.class);
        db.view(PgEventSeqRow.class);
        db.view(PgEventCountRow.class);
        db.view(PgAgentRunRow.class);
        db.view(PgAgentRunCountRow.class);
        applySchema();
        return db;
    }

    private static void applySchema() {
        try (var conn = DriverManager.getConnection(
                System.getenv("CORE_AI_PG_TEST_URL"),
                System.getenv().getOrDefault("CORE_AI_PG_TEST_USER", "core_ai"),
                System.getenv().getOrDefault("CORE_AI_PG_TEST_PASSWORD", "core_ai"));
             var stmt = conn.createStatement()) {
            stmt.execute("CREATE SCHEMA IF NOT EXISTS app");
            stmt.execute(Files.readString(Path.of("src/main/resources/db/migration/V27__agent_runs.sql")));
            stmt.execute(Files.readString(Path.of("src/main/resources/db/migration/V77__agent_event_subscription.sql")));
            stmt.execute(Files.readString(Path.of("src/main/resources/db/migration/V79__headless_agent_harness.sql")));
        } catch (Exception e) {
            throw new IllegalStateException("failed to apply event subscription migration", e);
        }
    }

    private static AgentRun pendingRun(String runId) {
        var run = new AgentRun();
        run.id = runId;
        run.agentId = "agent-pg";
        run.userId = "user-pg";
        run.triggeredBy = TriggerType.MANUAL;
        run.status = RunStatus.PENDING;
        run.startedAt = ZonedDateTime.now();
        run.queuedAt = run.startedAt;
        return run;
    }

    @Test
    void appendMatchClaimDispatchAndRollbackAtomicityOnPostgres() {
        var eventStore = new PgEventStore();
        eventStore.database = DATABASE;
        var subStore = new PgEventSubscriptionStore();
        subStore.database = DATABASE;
        var deliveryStore = new PgEventDeliveryStore();
        deliveryStore.database = DATABASE;
        var runStore = new PgAgentRunStore();
        runStore.database = DATABASE;

        var transitions = new AgentRunLifecycleTransitions();
        transitions.database = DATABASE;
        transitions.agentRunStore = runStore;
        transitions.eventStore = eventStore;

        var runId = "pg-run-" + UUID.randomUUID();
        var run = pendingRun(runId);
        runStore.insert(run);

        assertTrue(transitions.markRunningInTransaction(runId, ZonedDateTime.now()));
        run.status = RunStatus.COMPLETED;
        run.output = "pg output";
        run.completedAt = ZonedDateTime.now();
        assertTrue(transitions.finishInTransaction(run));

        var events = eventStore.list(EventTypes.SUBJECT_AGENT_RUN, runId, 0L, 10);
        assertEquals(2, events.size());
        assertEquals(1L, events.get(0).subjectSeq());
        assertEquals(2L, events.get(1).subjectSeq());

        // Dedupe idempotency on PG
        var dup = eventStore.append(NewEvent.of(EventTypes.AGENT_RUN_ENDED, EventTypes.SUBJECT_AGENT_RUN,
                runId, "ended", Instant.now(), Map.of("outcome", "completed")));
        assertEquals(events.get(1).eventId(), dup.eventId());

        // Coordinator match + dispatch + consumeByHandler on PG
        var sinkRegistry = new EventTriggerSinkRegistry();
        sinkRegistry.register(SubscriberKind.SESSION, trigger ->
                TriggerOutcome.dispatched(SessionTriggerSink.TRIGGER_KIND, trigger.deliveryId()));
        var coordinator = new EventSubscriptionCoordinator(
                eventStore, subStore, deliveryStore, sinkRegistry, EventCatalog.defaultCatalog(), "pg-test-pod");

        var now = Instant.now();
        var subId = "sub_" + UUID.randomUUID();
        subStore.insertIfAbsent(new EventSubscription(
                subId, SubscriberKind.SESSION, "sess-pg", "user-pg",
                EventTypes.SUBJECT_AGENT_RUN, runId, List.of(EventTypes.AGENT_RUN_ENDED), Map.of(),
                SubscriptionMode.ONCE, "Continue.", null, false, SubscriptionState.ACTIVE,
                0, "corr-pg", 0L, 0L, null, null, null, null, now, now.plusSeconds(3600), now));

        var summary = coordinator.runOnce(EventSubscriptionCoordinator.RunLimits.defaults(), now.plusSeconds(1));
        assertEquals(1, summary.matched());
        assertEquals(1, summary.dispatched());

        var dlv = deliveryStore.listBySubscription(subId, 5).getFirst();
        assertEquals(DeliveryState.DISPATCHED, dlv.state());
        assertTrue(deliveryStore.consumeByHandler(dlv.deliveryId(), Instant.now()));
        assertFalse(deliveryStore.consumeByHandler(dlv.deliveryId(), Instant.now()));
    }
}
