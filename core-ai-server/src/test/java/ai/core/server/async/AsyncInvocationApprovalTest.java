package ai.core.server.async;

import ai.core.api.server.async.AsyncInvocationStatus;
import ai.core.api.server.async.AsyncNotifyMode;
import ai.core.api.server.async.AsyncTargetType;
import ai.core.server.approval.ApprovalHostType;
import ai.core.server.approval.ApprovalWaitTimeoutAction;
import ai.core.server.approval.CheckpointResumeState;
import ai.core.server.approval.InMemoryToolApprovalStore;
import ai.core.server.approval.ToolApprovalCheckpointRecord;
import ai.core.server.approval.ToolApprovalRecord;
import ai.core.server.approval.ToolApprovalService;
import ai.core.server.approval.ToolApprovalStatus;
import ai.core.server.approval.ToolExecutionState;
import ai.core.server.artifact.PublicUrlConfiguration;
import ai.core.server.domain.AgentRun;
import ai.core.server.domain.RunStatus;
import ai.core.server.run.AgentRunStore;
import core.framework.db.Database;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.ZonedDateTime;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Unit tests for durable AsyncInvocation tool call approval parking, outbox emission,
 * deadline extension on requeue, and WAITING_APPROVAL cancellation.
 *
 * @author Stephen
 */
class AsyncInvocationApprovalTest {
    private static ToolApprovalRecord pendingRecord(String approvalId, String runId, String invocationId) {
        var r = new ToolApprovalRecord();
        r.approvalId = approvalId;
        r.hostType = ApprovalHostType.AGENT_RUN;
        r.hostId = runId;
        r.runId = runId;
        r.invocationId = invocationId;
        r.agentId = "agt_1";
        r.initiatorUserId = "user_1";
        r.expectedApproverId = "user_1";
        r.callId = "call_1";
        r.toolName = "refund_order";
        r.toolSourceType = "api";
        r.toolNamespace = "billing/Refund";
        r.canonicalArgsJson = "{\"order_id\":\"ORD-1\"}";
        r.argsSha256 = "sha_1";
        r.status = ToolApprovalStatus.PENDING;
        r.executionState = ToolExecutionState.NOT_STARTED;
        r.onWaitTimeout = ApprovalWaitTimeoutAction.TERMINATE_TIMEOUT;
        r.createdAt = ZonedDateTime.now();
        r.updatedAt = r.createdAt;
        return r;
    }

    private static ToolApprovalCheckpointRecord checkpointRecord(ToolApprovalRecord approval) {
        var cp = new ToolApprovalCheckpointRecord();
        cp.hostType = ApprovalHostType.AGENT_RUN;
        cp.hostId = approval.hostId;
        cp.runId = approval.runId;
        cp.invocationId = approval.invocationId;
        cp.approvalId = approval.approvalId;
        cp.checkpointVersion = 1;
        cp.originalInput = "refund ORD-1";
        cp.agentPersistenceJson = "{\"messages\":[]}";
        cp.harnessStateJson = "{}";
        cp.definitionSnapshotJson = "{\"id\":\"agt_1\",\"name\":\"billing\"}";
        cp.pendingCallJson = "{}";
        cp.remainingCallsJson = "[]";
        cp.runtimeVariablesJson = "{}";
        cp.resumeState = CheckpointResumeState.WAITING;
        cp.createdAt = approval.createdAt;
        cp.updatedAt = approval.updatedAt;
        return cp;
    }

    private static AsyncInvocation runningInvocation() {
        var inv = new AsyncInvocation();
        inv.id = "inv_1";
        inv.runId = "run_async_1";
        inv.requestId = "req_1";
        inv.businessUserId = "biz_1";
        inv.effectiveUserId = "user_1";
        inv.targetType = AsyncTargetType.AGENT;
        inv.targetId = "agt_1";
        inv.notifyMode = AsyncNotifyMode.KAFKA;
        inv.resultTopic = "async.results";
        inv.state = AsyncInvocationStatus.RUNNING;
        inv.stateVersion = 2;
        inv.epoch = 1L;
        inv.dispatchPayload = "{\"input\":\"do refund\"}";
        return inv;
    }

    @Test
    void parkForApprovalKeepsDispatchPayloadWritesOutboxWithoutTokenAndAllowsCancel() {
        var invStore = mock(AsyncInvocationStore.class);
        var outboxStore = mock(AsyncOutboxStore.class);
        var runStore = mock(AgentRunStore.class);
        var approvalStore = new InMemoryToolApprovalStore();
        var publicUrls = new PublicUrlConfiguration("https://app.example.com");

        var approvalService = new ToolApprovalService();
        approvalService.store = approvalStore;
        approvalService.publicUrlConfiguration = publicUrls;

        var finalizer = new AsyncInvocationFinalizer();
        finalizer.invocationStore = invStore;
        finalizer.outboxStore = outboxStore;
        finalizer.agentRunStore = runStore;
        finalizer.transactionRunner = new InMemoryTxRunner();

        var inv = runningInvocation();
        var run = new AgentRun();
        run.id = "run_async_1";
        run.agentId = "agt_1";
        run.userId = "user_1";
        run.status = RunStatus.RUNNING;
        when(invStore.parkForApprovalWithEpoch(eq("inv_1"), eq(1L), any(), any())).thenReturn(Boolean.TRUE);
        when(runStore.markWaitingApproval(any(AgentRun.class))).thenReturn(Boolean.TRUE);

        var approval = pendingRecord("apr_async_1", "run_async_1", "inv_1");
        assertTrue(finalizer.parkForApprovalWithEpoch(inv, approval, checkpointRecord(approval), run,
                publicUrls.toolApprovalPageUrl(approval.approvalId), approvalService));
        assertEquals(AsyncInvocationStatus.WAITING_APPROVAL, inv.state);
        assertNotNull(inv.dispatchPayload);

        var outboxCaptor = ArgumentCaptor.forClass(AsyncOutboxEvent.class);
        verify(outboxStore).insertIfAbsent(outboxCaptor.capture());
        assertEquals("APPROVAL_REQUIRED", outboxCaptor.getValue().eventType);
        assertTrue(outboxCaptor.getValue().payloadJson.contains("https://app.example.com/approvals/apr_async_1"));
        assertFalse(outboxCaptor.getValue().payloadJson.contains("cap_"));

        var asyncService = new AsyncInvocationService();
        asyncService.invocationStore = invStore;
        asyncService.finalizer = finalizer;
        asyncService.setToolApproval(approvalService, publicUrls);
        when(invStore.cancelWaitingApproval(eq("inv_1"), any())).thenReturn(Boolean.TRUE);
        when(runStore.cancelIfUnfinished(eq("run_async_1"), any())).thenReturn(Boolean.TRUE);

        var cancelled = asyncService.cancelInvocation(inv);
        assertEquals(AsyncInvocationStatus.CANCELLED, cancelled.state);
        assertEquals(ToolApprovalStatus.CANCELLED, approvalStore.findApproval("apr_async_1").orElseThrow().status);
    }

    @Test
    void requeueFromWaitingApprovalExtendsDeadlineByPauseDuration() {
        var pgDb = mock(Database.class);
        when(pgDb.execute(anyString(), any(Object[].class))).thenReturn(1);
        var pgAsync = new PgAsyncInvocationStore();
        pgAsync.database = pgDb;
        assertTrue(pgAsync.requeueFromWaitingApproval("inv_1", 7200L, ZonedDateTime.now()));
        var pgSql = ArgumentCaptor.forClass(String.class);
        verify(pgDb).execute(pgSql.capture(), any(Object[].class));
        assertTrue(pgSql.getValue().contains("deadline_at + make_interval(secs => ?)"));
        assertTrue(pgSql.getValue().contains("WHERE id = ? AND state = ?"));
    }

    private static final class InMemoryTxRunner implements AsyncTransactionRunner {
        @Override
        public void runInTransaction(Runnable work) {
            work.run();
        }

        @Override
        public boolean runInTransaction(BooleanSupplier work) {
            return work.getAsBoolean();
        }
    }
}
