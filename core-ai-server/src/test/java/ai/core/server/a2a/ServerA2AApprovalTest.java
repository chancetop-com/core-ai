package ai.core.server.a2a;

import ai.core.a2a.A2ATaskState;
import ai.core.api.a2a.TaskState;
import ai.core.server.approval.ApprovalChannel;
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
import ai.core.session.InProcessAgentSession;
import core.framework.web.exception.NotFoundException;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Verifies A2A unified approval CAS with Web approval and cross-pod task re-attachment on resume.
 *
 * @author Stephen
 */
class ServerA2AApprovalTest {
    private static final Instant BASE_TIME = Instant.parse("2026-12-25T10:00:00Z");

    private static ToolApprovalRecord pendingA2AApproval(ZonedDateTime now) {
        var approval = new ToolApprovalRecord();
        approval.approvalId = "apr_t32";
        approval.hostType = ApprovalHostType.SESSION;
        approval.hostId = "sess_32";
        approval.sessionId = "sess_32";
        approval.a2aTaskId = "task_32";
        approval.agentId = "agt_chat";
        approval.initiatorUserId = "owner-1";
        approval.expectedApproverId = "owner-1";
        approval.callId = "call_1";
        approval.toolName = "billing_RefundService_issueRefund";
        approval.toolSourceType = "api";
        approval.canonicalArgsJson = "{\"order_id\":\"ORD-1\"}";
        approval.argsSha256 = "sha256_expected";
        approval.status = ToolApprovalStatus.PENDING;
        approval.executionState = ToolExecutionState.NOT_STARTED;
        approval.onWaitTimeout = ApprovalWaitTimeoutAction.TERMINATE_TIMEOUT;
        approval.createdAt = now;
        approval.updatedAt = now;
        return approval;
    }

    private static ToolApprovalCheckpointRecord pendingA2ACheckpoint(ZonedDateTime now) {
        var cp = new ToolApprovalCheckpointRecord();
        cp.hostType = ApprovalHostType.SESSION;
        cp.hostId = "sess_32";
        cp.sessionId = "sess_32";
        cp.a2aTaskId = "task_32";
        cp.approvalId = "apr_t32";
        cp.checkpointVersion = 1;
        cp.originalInput = "refund";
        cp.agentPersistenceJson = "{\"messages\":[]}";
        cp.harnessStateJson = "{}";
        cp.definitionSnapshotJson = "{}";
        cp.pendingCallJson = "{}";
        cp.remainingCallsJson = "[]";
        cp.runtimeVariablesJson = "{}";
        cp.pausedAt = now;
        cp.resumeState = CheckpointResumeState.WAITING;
        cp.resumeEpoch = 0L;
        cp.resumeAttempts = 0;
        cp.createdAt = now;
        cp.updatedAt = now;
        return cp;
    }

    @Test
    void t32A2AUnifiedCasAndWebResumeReattachesTask() {
        var store = new InMemoryToolApprovalStore();
        var service = new ToolApprovalService();
        service.store = store;
        service.publicUrlConfiguration = new PublicUrlConfiguration("https://app.example.com");
        service.clock = Clock.fixed(BASE_TIME, ZoneOffset.UTC);

        var now = ZonedDateTime.ofInstant(BASE_TIME, ZoneOffset.UTC);
        service.parkInCurrentTransaction(pendingA2AApproval(now), pendingA2ACheckpoint(now));

        var a2a = new ServerA2AService();
        a2a.setToolApprovalService(service);
        var taskRegistry = mock(A2ATaskRegistry.class);
        a2a.taskRegistry = taskRegistry;

        var session = mock(InProcessAgentSession.class);
        when(session.id()).thenReturn("sess_32");
        var snap = new A2ATaskSnapshot();
        snap.taskId = "task_32";
        snap.contextId = "sess_32";
        snap.state = TaskState.INPUT_REQUIRED;
        when(taskRegistry.get("task_32")).thenReturn(snap);

        a2a.prepareTaskForApprovalResume("task_32", session);
        verify(session).onEvent(any());
        verify(taskRegistry).save(any(A2ATaskState.class));

        var decision = service.decideByHostCall(ApprovalHostType.SESSION, "sess_32", "call_1",
                new ToolApprovalService.DecideCommand(true, null, null, null, "sha256_expected", ApprovalChannel.A2A_REPLY),
                new ToolApprovalService.CallerIdentity("owner-1", false, null, null));
        assertEquals(ToolApprovalStatus.APPROVED, decision.status());
        assertEquals(ApprovalChannel.A2A_REPLY, store.findApproval("apr_t32").orElseThrow().decidedChannel);

        assertThrows(NotFoundException.class, () ->
                service.decideByHostCall(ApprovalHostType.SESSION, "sess_32", "call_1",
                        new ToolApprovalService.DecideCommand(true, null, null, null, "sha256_expected", ApprovalChannel.USER_SESSION),
                        new ToolApprovalService.CallerIdentity("owner-1", true, null, null)));
        verify(session, never()).approveToolCall(anyString(), any());
    }
}
