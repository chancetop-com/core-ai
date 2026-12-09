package ai.core.server.trace.maintenance;

import ai.core.server.domain.AgentRun;
import ai.core.server.domain.RunStatus;
import ai.core.server.run.AgentRunQuery;
import ai.core.server.run.AgentRunStore;
import ai.core.server.trace.TraceQuery;
import ai.core.server.trace.TraceStore;
import ai.core.server.trace.TraceUpdate;
import ai.core.server.trace.domain.Trace;
import ai.core.server.trace.domain.TraceStatus;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.Duration;
import java.time.ZonedDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * @author stephen
 */
class StaleRunCleanupServiceTest {
    private TraceStore traceStore;
    private AgentRunStore agentRunStore;

    @Test
    void failsRunAndTraceLeftRunningByACrash() {
        var service = service();
        var started = ZonedDateTime.now().minusMinutes(45);
        var lastSpan = ZonedDateTime.now().minusMinutes(40);
        var trace = trace("t-1", TraceStatus.RUNNING, started, lastSpan);
        when(traceStore.list(any(TraceQuery.class))).thenReturn(List.of(trace));
        when(traceStore.findByTraceId("t-1")).thenReturn(trace);
        when(agentRunStore.find(any(AgentRunQuery.class))).thenReturn(List.of(run("run-1", RunStatus.RUNNING, started, "t-1")));

        service.cleanup();

        var traceUpdate = ArgumentCaptor.forClass(TraceUpdate.class);
        verify(traceStore).update(traceUpdate.capture());
        var captured = traceUpdate.getValue();
        assertEquals("t-1", captured.traceId);
        assertEquals(TraceStatus.RUNNING, captured.requireStatus);
        assertEquals(TraceStatus.ERROR, captured.status);
        assertTrue(captured.errorMessage.contains("interrupted"));
        assertEquals(Duration.between(started, lastSpan).toMillis(), captured.durationMs);

        verify(agentRunStore).failIfUnfinished(eq("run-1"), argThat(error -> error.contains("interrupted")), any(ZonedDateTime.class));
    }

    @Test
    void reconcilesRunFromFinishedTrace() {
        var service = service();
        var started = ZonedDateTime.now().minusMinutes(45);
        var finishedAt = ZonedDateTime.now().minusMinutes(35);
        var trace = trace("t-1", TraceStatus.COMPLETED, started, finishedAt);
        trace.completedAt = finishedAt;
        trace.output = "the answer";
        when(traceStore.list(any(TraceQuery.class))).thenReturn(List.of());
        when(traceStore.findByTraceId("t-1")).thenReturn(trace);
        when(agentRunStore.find(any(AgentRunQuery.class))).thenReturn(List.of(run("run-1", RunStatus.RUNNING, started, "t-1")));

        service.cleanup();

        verify(agentRunStore).reconcileIfUnfinished(eq("run-1"), eq(true), eq("the answer"), isNull(), eq(finishedAt));
        verify(traceStore, never()).update(any(TraceUpdate.class));
    }

    @Test
    void leavesLiveRunAlone() {
        var service = service();
        var started = ZonedDateTime.now().minusMinutes(45);
        var trace = trace("t-1", TraceStatus.RUNNING, started, ZonedDateTime.now().minusMinutes(1));
        when(traceStore.list(any(TraceQuery.class))).thenReturn(List.of(trace));
        when(traceStore.findByTraceId("t-1")).thenReturn(trace);
        when(agentRunStore.find(any(AgentRunQuery.class))).thenReturn(List.of(run("run-1", RunStatus.RUNNING, started, "t-1")));

        service.cleanup();

        verify(traceStore, never()).update(any(TraceUpdate.class));
        verify(agentRunStore, never()).failIfUnfinished(any(), any(), any());
        verify(agentRunStore, never()).reconcileIfUnfinished(any(), anyBoolean(), any(), any(), any());
    }

    @Test
    void ignoresTracesStillReceivingSpans() {
        var service = service();
        var started = ZonedDateTime.now().minusHours(2);
        var trace = trace("t-1", TraceStatus.RUNNING, started, ZonedDateTime.now());
        when(traceStore.list(any(TraceQuery.class))).thenReturn(List.of(trace));
        when(agentRunStore.find(any(AgentRunQuery.class))).thenReturn(List.of());

        service.cleanup();

        verify(traceStore, never()).update(any(TraceUpdate.class));
    }

    @Test
    void failsRunWithoutTrace() {
        var service = service();
        var run = run("run-1", RunStatus.RUNNING, ZonedDateTime.now().minusHours(1), null);
        when(traceStore.list(any(TraceQuery.class))).thenReturn(List.of());
        when(agentRunStore.find(any(AgentRunQuery.class))).thenReturn(List.of(run));

        service.cleanup();

        verify(agentRunStore).failIfUnfinished(eq("run-1"), argThat(error -> error.contains("interrupted")), any(ZonedDateTime.class));
    }

    @Test
    void excludesManagedAsyncRunsFromStaleRunQuery() {
        var service = service();
        when(traceStore.list(any(TraceQuery.class))).thenReturn(List.of());
        when(agentRunStore.find(any(AgentRunQuery.class))).thenReturn(List.of());

        service.cleanup();

        var queryCaptor = ArgumentCaptor.forClass(AgentRunQuery.class);
        verify(agentRunStore).find(queryCaptor.capture());
        assertTrue(queryCaptor.getValue().excludeManagedAsync);
    }

    private Trace trace(String traceId, TraceStatus status, ZonedDateTime startedAt, ZonedDateTime updatedAt) {
        var trace = new Trace();
        trace.traceId = traceId;
        trace.status = status;
        trace.startedAt = startedAt;
        trace.updatedAt = updatedAt;
        return trace;
    }

    private AgentRun run(String id, RunStatus status, ZonedDateTime startedAt, String traceId) {
        var run = new AgentRun();
        run.id = id;
        run.status = status;
        run.startedAt = startedAt;
        run.traceId = traceId;
        return run;
    }

    private StaleRunCleanupService service() {
        var service = new StaleRunCleanupService();
        traceStore = mock(TraceStore.class);
        service.traceStore = traceStore;
        agentRunStore = mock(AgentRunStore.class);
        service.agentRunStore = agentRunStore;
        return service;
    }
}
