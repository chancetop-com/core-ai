package ai.core.server.event;

import ai.core.event.EventTriggerPrompt;
import ai.core.event.EventTypes;
import ai.core.event.InMemoryEventSubscriptionRuntime;
import ai.core.server.domain.AgentRun;
import ai.core.server.domain.RunStatus;
import ai.core.server.domain.TriggerType;
import ai.core.server.run.AgentRunStore;
import core.framework.db.Database;
import core.framework.db.Transaction;
import org.junit.jupiter.api.Test;

import java.time.ZonedDateTime;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * @author stephen
 */
class AgentRunLifecycleTransitionsTest {

    private static AgentRun run(String id, RunStatus status) {
        var r = new AgentRun();
        r.id = id;
        r.agentId = "agent-1";
        r.userId = "user-1";
        r.triggeredBy = TriggerType.MANUAL;
        r.status = status;
        r.startedAt = ZonedDateTime.now().minusSeconds(5);
        r.queuedAt = r.startedAt.minusSeconds(1);
        return r;
    }

    @Test
    void emitsStartedBeforeEndedAndDeduplicatesTerminalEvents() {
        var runtime = new InMemoryEventSubscriptionRuntime();
        var runStore = mock(AgentRunStore.class);
        var entity = run("run-1", RunStatus.PENDING);
        when(runStore.markRunningIfPending(any(), any())).thenReturn(Boolean.TRUE);
        when(runStore.get("run-1")).thenReturn(Optional.of(entity));
        when(runStore.replaceIfUnfinished(any())).thenReturn(Boolean.TRUE);

        var transitions = new AgentRunLifecycleTransitions();
        transitions.agentRunStore = runStore;
        transitions.eventStore = runtime.eventStore();

        assertTrue(transitions.markRunning("run-1", ZonedDateTime.now()));
        entity.status = RunStatus.COMPLETED;
        entity.output = "x".repeat(EventTriggerPrompt.MAX_OUTPUT_PREVIEW_CHARS + 500);
        entity.completedAt = ZonedDateTime.now();
        assertTrue(transitions.finish(entity));
        // Duplicate terminal attempt is deduplicated by event store even if called again
        assertTrue(transitions.finish(entity));

        var events = runtime.eventStore().list(EventTypes.SUBJECT_AGENT_RUN, "run-1", 0L, 10);
        assertEquals(2, events.size());
        assertEquals(EventTypes.AGENT_RUN_STARTED, events.get(0).type());
        assertEquals(1L, events.get(0).subjectSeq());
        assertEquals(EventTypes.AGENT_RUN_ENDED, events.get(1).type());
        assertEquals(2L, events.get(1).subjectSeq());
        assertEquals("completed", events.get(1).payload().get("outcome"));
        assertEquals(Boolean.TRUE, events.get(1).payload().get("outputTruncated"));
        assertEquals(EventTriggerPrompt.MAX_OUTPUT_PREVIEW_CHARS,
                String.valueOf(events.get(1).payload().get("outputPreview")).length());
        assertNull(events.get(1).payload().get("transcript"));
        assertNull(events.get(1).payload().get("errorStack"));
    }

    @Test
    void coversAllTerminalOutcomes() {
        var runtime = new InMemoryEventSubscriptionRuntime();
        var runStore = mock(AgentRunStore.class);
        when(runStore.replaceIfUnfinished(any())).thenReturn(Boolean.TRUE);
        when(runStore.cancelIfUnfinished(any(), any())).thenReturn(Boolean.TRUE);
        when(runStore.rejectIfPending(any())).thenReturn(Boolean.TRUE);
        when(runStore.reconcileIfUnfinished(any(), any(Boolean.class), any(), any(), any())).thenReturn(Boolean.TRUE);
        when(runStore.failIfUnfinished(any(), any(), any())).thenReturn(Boolean.TRUE);

        var transitions = new AgentRunLifecycleTransitions();
        transitions.agentRunStore = runStore;
        transitions.eventStore = runtime.eventStore();

        var timeoutRun = run("run-timeout", RunStatus.TIMEOUT);
        timeoutRun.error = "execution timed out";
        timeoutRun.completedAt = ZonedDateTime.now();
        transitions.finish(timeoutRun);
        assertEquals("timeout", runtime.eventStore().list(EventTypes.SUBJECT_AGENT_RUN, "run-timeout", 0, 5).getFirst().payload().get("outcome"));

        when(runStore.get("run-cancel")).thenReturn(Optional.of(run("run-cancel", RunStatus.CANCELLED)));
        transitions.cancel("run-cancel", ZonedDateTime.now());
        assertEquals("cancelled", runtime.eventStore().list(EventTypes.SUBJECT_AGENT_RUN, "run-cancel", 0, 5).getFirst().payload().get("outcome"));

        var rejectedRun = run("run-reject", RunStatus.PENDING);
        transitions.reject(rejectedRun, "run_queue");
        assertEquals("rejected", runtime.eventStore().list(EventTypes.SUBJECT_AGENT_RUN, "run-reject", 0, 5).getFirst().payload().get("outcome"));

        var skippedRun = run("run-skip", RunStatus.SKIPPED);
        transitions.insertSkipped(skippedRun);
        assertEquals("skipped", runtime.eventStore().list(EventTypes.SUBJECT_AGENT_RUN, "run-skip", 0, 5).getFirst().payload().get("outcome"));

        when(runStore.get("run-rec")).thenReturn(Optional.of(run("run-rec", RunStatus.COMPLETED)));
        transitions.reconciled("run-rec", true, "ok", null, ZonedDateTime.now());
        assertEquals("completed", runtime.eventStore().list(EventTypes.SUBJECT_AGENT_RUN, "run-rec", 0, 5).getFirst().payload().get("outcome"));

        when(runStore.get("run-int")).thenReturn(Optional.of(run("run-int", RunStatus.FAILED)));
        transitions.failInterrupted("run-int", "interrupted", ZonedDateTime.now());
        assertEquals("failed", runtime.eventStore().list(EventTypes.SUBJECT_AGENT_RUN, "run-int", 0, 5).getFirst().payload().get("outcome"));
    }

    @Test
    void rollsBackTransactionWithoutCommitWhenEventAppendFails() {
        var db = mock(Database.class);
        var tx = mock(Transaction.class);
        when(db.beginTransaction()).thenReturn(tx);
        var runStore = mock(AgentRunStore.class);
        when(runStore.replaceIfUnfinished(any())).thenReturn(Boolean.TRUE);
        var failingEventStore = mock(ai.core.event.EventStore.class);
        when(failingEventStore.append(any())).thenThrow(new IllegalStateException("event disk full"));

        var transitions = new AgentRunLifecycleTransitions();
        transitions.database = db;
        transitions.agentRunStore = runStore;
        transitions.eventStore = failingEventStore;

        var entity = run("run-fail-tx", RunStatus.COMPLETED);
        entity.completedAt = ZonedDateTime.now();
        assertThrows(IllegalStateException.class, () -> transitions.finishInTransaction(entity));
        verify(tx, never()).commit();
        verify(tx).close();
    }

    @Test
    void doesNotEmitEventWhenConditionalUpdateLosesRace() {
        var runtime = new InMemoryEventSubscriptionRuntime();
        var runStore = mock(AgentRunStore.class);
        when(runStore.replaceIfUnfinished(any())).thenReturn(Boolean.FALSE);

        var transitions = new AgentRunLifecycleTransitions();
        transitions.agentRunStore = runStore;
        transitions.eventStore = runtime.eventStore();

        assertFalse(transitions.finish(run("run-lost", RunStatus.COMPLETED)));
        assertTrue(runtime.eventStore().list(EventTypes.SUBJECT_AGENT_RUN, "run-lost", 0, 5).isEmpty());
    }
}
