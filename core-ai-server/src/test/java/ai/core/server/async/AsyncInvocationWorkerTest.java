package ai.core.server.async;

import ai.core.agent.CancelReason;
import ai.core.api.server.async.AsyncInvocationStatus;
import ai.core.api.server.async.AsyncNotifyMode;
import ai.core.api.server.async.AsyncTargetType;
import ai.core.server.domain.AgentDefinition;
import ai.core.server.domain.AgentRun;
import ai.core.server.domain.DefinitionType;
import ai.core.server.domain.FileRecord;
import ai.core.server.domain.RunStatus;
import ai.core.server.domain.TokenUsage;
import ai.core.server.file.FileService;
import ai.core.server.messaging.PodRegistry;
import ai.core.server.run.AgentRunExecutionCore;
import ai.core.server.run.AgentRunStore;
import ai.core.utils.JsonUtil;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.nio.file.Path;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Optional;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Unit tests for {@link AsyncInvocationWorker} and {@link AsyncInvocationFinalizer}.
 *
 * @author xander
 */
class AsyncInvocationWorkerTest {
    @Test
    void executesClaimedInvocationAndEnqueuesKafkaOutboxAtomically() {
        var harness = harness();
        var invocation = leasedInvocation("inv-1", "run-1", AsyncNotifyMode.KAFKA, "async.results");
        var usage = new TokenUsage();
        usage.input = 100L;
        usage.output = 50L;
        when(harness.invocationStore.markRunning(eq("inv-1"), eq("pod-a"), eq(1L), anyInt(), any())).thenReturn(Boolean.TRUE);
        when(harness.agentRunStore.get("run-1")).thenReturn(Optional.of(pendingRun("run-1")));
        when(harness.executionCore.execute(any())).thenReturn(
                AgentRunExecutionCore.ExecutionOutcome.succeeded("final answer", usage, List.of(), "trace-1"));
        when(harness.invocationStore.finalizeWithEpoch(any())).thenReturn(Boolean.TRUE);

        harness.worker.executeClaimed(invocation);

        var outboxCaptor = ArgumentCaptor.forClass(AsyncOutboxEvent.class);
        verify(harness.outboxStore).insertIfAbsent(outboxCaptor.capture());
        var outbox = outboxCaptor.getValue();
        assertEquals("async.results", outbox.destination);
        assertEquals("SUCCEEDED", outbox.statusLabel);
        assertEquals("RUN_TERMINAL", outbox.eventType);
        assertEquals(AsyncInvocationStatus.SUCCEEDED, invocation.state);
        assertNull(invocation.dispatchPayload);
        verify(harness.agentRunStore).replaceIfUnfinished(any());
    }

    @Test
    void marksMaxTurnsExceededAsFailedNotSucceeded() {
        var harness = harness();
        var invocation = leasedInvocation("inv-1", "run-1", AsyncNotifyMode.POLL_ONLY, null);
        when(harness.invocationStore.markRunning(eq("inv-1"), eq("pod-a"), eq(1L), anyInt(), any())).thenReturn(Boolean.TRUE);
        when(harness.agentRunStore.get("run-1")).thenReturn(Optional.of(pendingRun("run-1")));
        when(harness.executionCore.execute(any())).thenReturn(
                AgentRunExecutionCore.ExecutionOutcome.failed(AsyncErrorCodes.MAX_TURNS_EXCEEDED,
                        "max turns reached: 10", null, null, null, "trace-1"));
        when(harness.invocationStore.finalizeWithEpoch(any())).thenReturn(Boolean.TRUE);

        harness.worker.executeClaimed(invocation);

        assertEquals(AsyncInvocationStatus.FAILED, invocation.state);
        assertEquals(AsyncErrorCodes.MAX_TURNS_EXCEEDED, invocation.errorCode);
        verify(harness.outboxStore, never()).insertIfAbsent(any());
    }

    @Test
    void skipsOutboxAndRunProjectionWhenEpochFencingRejectsFinalize() {
        var harness = harness();
        var invocation = leasedInvocation("inv-1", "run-1", AsyncNotifyMode.KAFKA, "async.results");
        when(harness.invocationStore.markRunning(eq("inv-1"), eq("pod-a"), eq(1L), anyInt(), any())).thenReturn(Boolean.TRUE);
        when(harness.agentRunStore.get("run-1")).thenReturn(Optional.of(pendingRun("run-1")));
        when(harness.executionCore.execute(any())).thenReturn(
                AgentRunExecutionCore.ExecutionOutcome.succeeded("late output", null, null, null));
        when(harness.invocationStore.finalizeWithEpoch(any())).thenReturn(Boolean.FALSE);

        harness.worker.executeClaimed(invocation);

        verify(harness.outboxStore, never()).insertIfAbsent(any());
        verify(harness.agentRunStore, never()).replaceIfUnfinished(any());
    }

    @Test
    void spillsOversizedOutputToFileStorageAndSetsTruncatedFlag() {
        var harness = harness();
        var invocation = leasedInvocation("inv-1", "run-1", AsyncNotifyMode.KAFKA, "async.results");
        var hugeOutput = "x".repeat(AsyncInvocationFinalizer.MAX_INLINE_OUTPUT_BYTES + 1024);
        var uploaded = new FileRecord();
        uploaded.id = "file-big-1";
        when(harness.fileService.upload(eq("api:biz-1"), any(), eq("text/plain"), any(Path.class), anyBoolean()))
                .thenReturn(uploaded);
        when(harness.agentRunStore.get("run-1")).thenReturn(Optional.of(pendingRun("run-1")));
        when(harness.invocationStore.finalizeWithEpoch(any())).thenReturn(Boolean.TRUE);

        var ok = harness.finalizer.finalizeWithEpoch(invocation, new AsyncInvocationFinalizer.FinalizationData(
                AsyncInvocationStatus.SUCCEEDED, hugeOutput, null, null, Boolean.FALSE, false,
                null, null, null, null, ZonedDateTime.now()));

        assertTrue(ok);
        assertEquals(Boolean.TRUE, invocation.outputTruncated);
        assertEquals("file-big-1", invocation.outputFileId);
        assertEquals(AsyncInvocationFinalizer.MAX_INLINE_OUTPUT_BYTES, invocation.output.length());
    }

    @Test
    void cancelLocalForwardsCancelToExecutionCoreWhenActive() {
        var harness = harness();
        var invocation = leasedInvocation("inv-1", "run-1", AsyncNotifyMode.POLL_ONLY, null);
        when(harness.invocationStore.markRunning(eq("inv-1"), eq("pod-a"), eq(1L), anyInt(), any())).thenReturn(Boolean.TRUE);
        when(harness.agentRunStore.get("run-1")).thenReturn(Optional.of(pendingRun("run-1")));
        when(harness.invocationStore.finalizeWithEpoch(any())).thenReturn(Boolean.TRUE);
        when(harness.executionCore.execute(any())).thenAnswer(inv -> {
            assertTrue(harness.worker.cancelLocal("inv-1"));
            verify(harness.executionCore).cancelLocal("run-1", CancelReason.USER_CANCELLED);
            return AgentRunExecutionCore.ExecutionOutcome.cancelled(null, null, null);
        });

        harness.worker.executeClaimed(invocation);

        assertEquals(AsyncInvocationStatus.CANCELLED, invocation.state);
        assertFalse(harness.worker.cancelLocal("inv-1"));
    }

    @Test
    void respectsPerBusinessInflightCapDuringFairClaim() {
        var harness = harness();
        var control = AsyncKafkaControl.defaults();
        control.defaultMaxInflightPerBiz = 2;
        when(harness.kafkaControlStore.get()).thenReturn(control);
        when(harness.invocationStore.findReadyBusinessIds(anyInt())).thenReturn(List.of("biz-1", "biz-2"));
        when(harness.invocationStore.countInflightByBusiness("biz-1")).thenReturn(2L);
        when(harness.invocationStore.countInflightByBusiness("biz-2")).thenReturn(0L);
        when(harness.invocationStore.claimNextForBusiness("biz-2", "pod-a", AsyncInvocationWorker.LEASE_SECONDS))
                .thenReturn(Optional.empty());

        assertFalse(harness.worker.pollOnce());
        verify(harness.invocationStore, never()).claimNextForBusiness(eq("biz-1"), any(), anyInt());
        verify(harness.invocationStore).claimNextForBusiness("biz-2", "pod-a", AsyncInvocationWorker.LEASE_SECONDS);
    }

    private Harness harness() {
        var invocationStore = mock(AsyncInvocationStore.class);
        var outboxStore = mock(AsyncOutboxStore.class);
        var kafkaControlStore = mock(AsyncKafkaControlStore.class);
        var agentRunStore = mock(AgentRunStore.class);
        var executionCore = mock(AgentRunExecutionCore.class);
        var fileService = mock(FileService.class);
        var podRegistry = mock(PodRegistry.class);
        when(podRegistry.podId()).thenReturn("pod-a");
        when(kafkaControlStore.get()).thenReturn(AsyncKafkaControl.defaults());

        var finalizer = new AsyncInvocationFinalizer();
        finalizer.invocationStore = invocationStore;
        finalizer.outboxStore = outboxStore;
        finalizer.agentRunStore = agentRunStore;
        finalizer.fileService = fileService;
        finalizer.transactionRunner = BooleanSupplier::getAsBoolean;

        var worker = new AsyncInvocationWorker(2);
        worker.invocationStore = invocationStore;
        worker.kafkaControlStore = kafkaControlStore;
        worker.agentRunStore = agentRunStore;
        worker.executionCore = executionCore;
        worker.finalizer = finalizer;
        worker.fileService = fileService;
        worker.podRegistry = podRegistry;

        return new Harness(worker, finalizer, invocationStore, outboxStore, kafkaControlStore, agentRunStore, executionCore, fileService);
    }

    private AsyncInvocation leasedInvocation(String id, String runId, AsyncNotifyMode notifyMode, String resultTopic) {
        var def = new AgentDefinition();
        def.id = "agent-1";
        def.type = DefinitionType.AGENT;
        var payload = new AsyncDispatchPayload();
        payload.definition = def;
        payload.input = "hello";

        var inv = new AsyncInvocation();
        inv.id = id;
        inv.businessUserId = "api:biz-1";
        inv.effectiveUserId = "api:biz-1";
        inv.source = AsyncAdmissionService.SOURCE_HTTP;
        inv.requestId = "req-" + id;
        inv.requestHash = "hash";
        inv.targetType = AsyncTargetType.AGENT;
        inv.targetId = "agent-1";
        inv.notifyMode = notifyMode;
        inv.resultTopic = resultTopic;
        inv.runId = runId;
        inv.state = AsyncInvocationStatus.LEASED;
        inv.stateVersion = 2;
        inv.epoch = 1L;
        inv.ownerInstance = "pod-a";
        inv.dispatchPayload = JsonUtil.toJson(payload);
        return inv;
    }

    private AgentRun pendingRun(String runId) {
        var run = new AgentRun();
        run.id = runId;
        run.agentId = "agent-1";
        run.userId = "api:biz-1";
        run.status = RunStatus.PENDING;
        run.startedAt = ZonedDateTime.now();
        return run;
    }

    private record Harness(AsyncInvocationWorker worker, AsyncInvocationFinalizer finalizer,
                           AsyncInvocationStore invocationStore, AsyncOutboxStore outboxStore,
                           AsyncKafkaControlStore kafkaControlStore, AgentRunStore agentRunStore,
                           AgentRunExecutionCore executionCore, FileService fileService) {
    }
}
