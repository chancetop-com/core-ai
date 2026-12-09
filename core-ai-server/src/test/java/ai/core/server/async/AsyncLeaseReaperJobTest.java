package ai.core.server.async;

import ai.core.api.server.async.AsyncInvocationStatus;
import ai.core.api.server.async.AsyncNotifyMode;
import ai.core.api.server.async.AsyncTargetType;
import ai.core.server.run.AgentRunStore;
import ai.core.server.trace.TraceStore;
import ai.core.server.trace.domain.Trace;
import ai.core.server.trace.domain.TraceStatus;
import org.junit.jupiter.api.Test;

import java.time.ZonedDateTime;
import java.util.List;
import java.util.Optional;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Unit tests for {@link AsyncLeaseReaperJob}.
 *
 * @author xander
 */
class AsyncLeaseReaperJobTest {
    @Test
    void requeuesExpiredLeasedInvocationWithoutMarkingUnknown() {
        var harness = harness();
        var leased = invocation("inv-leased", AsyncInvocationStatus.LEASED, 1L, null);
        when(harness.invocationStore.findExpiredQueuedPastDeadline(anyInt())).thenReturn(List.of());
        when(harness.invocationStore.findExpiredLeases(anyInt())).thenReturn(List.of(leased));
        when(harness.invocationStore.requeueExpiredLeased("inv-leased", 1L)).thenReturn(Boolean.TRUE);

        harness.job.reap();

        verify(harness.invocationStore).requeueExpiredLeased("inv-leased", 1L);
        verify(harness.invocationStore, never()).finalizeWithEpoch(any());
    }

    @Test
    void marksExpiredRunningInvocationUnknownWhenTraceNotTerminal() {
        var harness = harness();
        var running = invocation("inv-running", AsyncInvocationStatus.RUNNING, 2L, "trace-1");
        when(harness.invocationStore.findExpiredQueuedPastDeadline(anyInt())).thenReturn(List.of());
        when(harness.invocationStore.findExpiredLeases(anyInt())).thenReturn(List.of(running));
        when(harness.traceStore.findByTraceId("trace-1")).thenReturn(null);
        when(harness.invocationStore.finalizeWithEpoch(any())).thenReturn(Boolean.TRUE);

        harness.job.reap();

        assertEquals(AsyncInvocationStatus.UNKNOWN, running.state);
        assertEquals(AsyncErrorCodes.EXECUTION_OUTCOME_UNKNOWN, running.errorCode);
        assertEquals(Boolean.TRUE, running.effectsMayHaveOccurred);
        verify(harness.outboxStore).insertIfAbsent(any());
        verify(harness.invocationStore, never()).requeueExpiredLeased(any(), eq(2L));
    }

    @Test
    void reconcilesExpiredRunningInvocationFromCompletedTrace() {
        var harness = harness();
        var running = invocation("inv-reconcile", AsyncInvocationStatus.RUNNING, 3L, "trace-done");
        var trace = new Trace();
        trace.traceId = "trace-done";
        trace.status = TraceStatus.COMPLETED;
        trace.output = "recovered output";
        trace.completedAt = ZonedDateTime.now().minusSeconds(10);
        when(harness.invocationStore.findExpiredQueuedPastDeadline(anyInt())).thenReturn(List.of());
        when(harness.invocationStore.findExpiredLeases(anyInt())).thenReturn(List.of(running));
        when(harness.traceStore.findByTraceId("trace-done")).thenReturn(trace);
        when(harness.invocationStore.finalizeWithEpoch(any())).thenReturn(Boolean.TRUE);

        harness.job.reap();

        assertEquals(AsyncInvocationStatus.SUCCEEDED, running.state);
        assertEquals("recovered output", running.output);
        verify(harness.outboxStore).insertIfAbsent(any());
    }

    @Test
    void expiresQueuedInvocationPastDeadlineAndEnqueuesOutbox() {
        var harness = harness();
        var queued = invocation("inv-deadline", AsyncInvocationStatus.QUEUED, 0L, null);
        when(harness.invocationStore.findExpiredQueuedPastDeadline(anyInt())).thenReturn(List.of(queued));
        when(harness.invocationStore.findExpiredLeases(anyInt())).thenReturn(List.of());
        when(harness.invocationStore.expireQueuedDeadline(eq("inv-deadline"), any())).thenReturn(Boolean.TRUE);

        harness.job.reap();

        assertEquals(AsyncInvocationStatus.TIMED_OUT, queued.state);
        assertEquals(AsyncErrorCodes.DEADLINE_EXCEEDED, queued.errorCode);
        verify(harness.outboxStore).insertIfAbsent(any());
    }

    private Harness harness() {
        var invocationStore = mock(AsyncInvocationStore.class);
        var outboxStore = mock(AsyncOutboxStore.class);
        var agentRunStore = mock(AgentRunStore.class);
        var traceStore = mock(TraceStore.class);
        when(agentRunStore.get(any())).thenReturn(Optional.empty());

        var finalizer = new AsyncInvocationFinalizer();
        finalizer.invocationStore = invocationStore;
        finalizer.outboxStore = outboxStore;
        finalizer.agentRunStore = agentRunStore;
        finalizer.transactionRunner = BooleanSupplier::getAsBoolean;

        var job = new AsyncLeaseReaperJob();
        job.invocationStore = invocationStore;
        job.agentRunStore = agentRunStore;
        job.traceStore = traceStore;
        job.finalizer = finalizer;

        return new Harness(job, invocationStore, outboxStore, traceStore);
    }

    private AsyncInvocation invocation(String id, AsyncInvocationStatus state, long epoch, String traceId) {
        var inv = new AsyncInvocation();
        inv.id = id;
        inv.businessUserId = "api:biz-1";
        inv.effectiveUserId = "api:biz-1";
        inv.requestId = "req-" + id;
        inv.requestHash = "hash";
        inv.targetType = AsyncTargetType.AGENT;
        inv.targetId = "agent-1";
        inv.notifyMode = AsyncNotifyMode.KAFKA;
        inv.resultTopic = "async.results";
        inv.runId = "run-" + id;
        inv.traceId = traceId;
        inv.state = state;
        inv.stateVersion = 1;
        inv.epoch = epoch;
        return inv;
    }

    private record Harness(AsyncLeaseReaperJob job, AsyncInvocationStore invocationStore,
                           AsyncOutboxStore outboxStore, TraceStore traceStore) {
    }
}
