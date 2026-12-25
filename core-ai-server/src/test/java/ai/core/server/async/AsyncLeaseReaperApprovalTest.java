package ai.core.server.async;

import ai.core.api.server.async.AsyncInvocationStatus;
import ai.core.server.approval.ApprovalHostType;
import ai.core.server.approval.ApprovalWaitTimeoutAction;
import ai.core.server.approval.CheckpointResumeState;
import ai.core.server.approval.InMemoryToolApprovalStore;
import ai.core.server.approval.ToolApprovalCheckpointRecord;
import ai.core.server.approval.ToolApprovalRecord;
import ai.core.server.approval.ToolApprovalStatus;
import ai.core.server.approval.ToolExecutionState;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Verifies durable async lease reaper marks EXECUTING tool approvals as EXECUTION_UNKNOWN fail-closed.
 *
 * @author Stephen
 */
class AsyncLeaseReaperApprovalTest {
    private static ToolApprovalRecord executingApproval(ZonedDateTime now) {
        var approval = new ToolApprovalRecord();
        approval.approvalId = "apr_e2";
        approval.hostType = ApprovalHostType.AGENT_RUN;
        approval.hostId = "run_e2";
        approval.runId = "run_e2";
        approval.agentId = "agt_1";
        approval.initiatorUserId = "owner-1";
        approval.expectedApproverId = "owner-1";
        approval.callId = "call_1";
        approval.toolName = "billing_RefundService_issueRefund";
        approval.toolSourceType = "api";
        approval.canonicalArgsJson = "{\"order_id\":\"ORD-1\"}";
        approval.argsSha256 = "sha256_expected";
        approval.status = ToolApprovalStatus.APPROVED;
        approval.executionState = ToolExecutionState.EXECUTING;
        approval.onWaitTimeout = ApprovalWaitTimeoutAction.TERMINATE_TIMEOUT;
        approval.createdAt = now;
        approval.updatedAt = now;
        return approval;
    }

    private static ToolApprovalCheckpointRecord claimedCheckpoint(ZonedDateTime now) {
        var cp = new ToolApprovalCheckpointRecord();
        cp.hostType = ApprovalHostType.AGENT_RUN;
        cp.hostId = "run_e2";
        cp.runId = "run_e2";
        cp.approvalId = "apr_e2";
        cp.checkpointVersion = 1;
        cp.originalInput = "refund";
        cp.agentPersistenceJson = "{\"messages\":[]}";
        cp.harnessStateJson = "{}";
        cp.definitionSnapshotJson = "{}";
        cp.pendingCallJson = "{}";
        cp.remainingCallsJson = "[]";
        cp.runtimeVariablesJson = "{}";
        cp.pausedAt = now;
        cp.resumeState = CheckpointResumeState.CLAIMED;
        cp.resumeEpoch = 3L;
        cp.resumeAttempts = 1;
        cp.createdAt = now;
        cp.updatedAt = now;
        return cp;
    }

    @Test
    void e2AsyncLeaseReaperMarksExecutingApprovalUnknownFailClosed() {
        var now = ZonedDateTime.ofInstant(Instant.parse("2026-12-25T10:00:00Z"), ZoneOffset.UTC);
        var store = new InMemoryToolApprovalStore();
        store.insertApproval(executingApproval(now));
        store.upsertCheckpoint(claimedCheckpoint(now));

        var inv = new AsyncInvocation();
        inv.id = "inv_e2";
        inv.runId = "run_e2";
        inv.state = AsyncInvocationStatus.RUNNING;
        inv.epoch = 3L;

        var invStore = mock(AsyncInvocationStore.class);
        when(invStore.findExpiredQueuedPastDeadline(100)).thenReturn(List.of());
        when(invStore.findExpiredLeases(100)).thenReturn(List.of(inv));
        var finalizer = mock(AsyncInvocationFinalizer.class);
        when(finalizer.finalizeWithEpoch(eq(inv), any())).thenReturn(Boolean.TRUE);

        var reaper = new AsyncLeaseReaperJob();
        reaper.invocationStore = invStore;
        reaper.finalizer = finalizer;
        reaper.setToolApprovalStore(store);

        reaper.reap();

        assertEquals(ToolExecutionState.EXECUTION_UNKNOWN, store.findApproval("apr_e2").orElseThrow().executionState);
        assertEquals(CheckpointResumeState.FAILED, store.findCheckpoint(ApprovalHostType.AGENT_RUN, "run_e2").orElseThrow().resumeState);
        var dataCaptor = ArgumentCaptor.forClass(AsyncInvocationFinalizer.FinalizationData.class);
        verify(finalizer).finalizeWithEpoch(eq(inv), dataCaptor.capture());
        assertEquals(AsyncInvocationStatus.UNKNOWN, dataCaptor.getValue().status());
        assertTrue(dataCaptor.getValue().effectsMayHaveOccurred());
        assertEquals(Boolean.FALSE, dataCaptor.getValue().retryable());
        verify(invStore, never()).requeueExpiredLeased(anyString(), any(Long.class));
    }
}
