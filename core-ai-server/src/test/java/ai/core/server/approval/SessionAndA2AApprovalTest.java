package ai.core.server.approval;

import ai.core.api.server.approval.ApprovalDecisionActionView;
import ai.core.api.server.approval.ApprovalDecisionRequest;
import ai.core.api.server.approval.PreviewApprovalRequest;
import ai.core.api.server.session.ApprovalDecision;
import ai.core.api.server.session.ApproveToolCallRequest;
import ai.core.api.server.session.SessionStatus;
import ai.core.api.server.session.StatusChangeEvent;
import ai.core.server.apiuser.PermissionService;
import ai.core.server.artifact.PublicUrlConfiguration;
import ai.core.server.messaging.CommandType;
import ai.core.server.messaging.PgCommandQueue;
import ai.core.server.messaging.SessionCommand;
import ai.core.server.messaging.SessionCommandApprovalHelper;
import ai.core.server.messaging.SessionOwnershipRegistry;
import ai.core.server.messaging.TurnStateRegistry;
import ai.core.server.session.AgentSessionManager;
import ai.core.server.session.SessionApprovalHostAdapter;
import ai.core.server.web.SessionWebApprovalBridge;
import ai.core.server.web.auth.AuthContext;
import ai.core.session.InProcessAgentSession;
import core.framework.api.http.HTTPStatus;
import core.framework.web.Request;
import core.framework.web.WebContext;
import core.framework.web.exception.ConflictException;
import core.framework.web.exception.UnauthorizedException;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Verifies Batch 2 SESSION host adapter, fixed-page Q2 login four-state enforcement,
 * cross-pod RESUME_APPROVAL routing, post-eviction rebuild, and decideByHostCall digest check.
 *
 * @author Stephen
 */
class SessionAndA2AApprovalTest {
    private static final Instant BASE_TIME = Instant.parse("2026-12-25T10:00:00Z");

    private static ToolApprovalService newService(InMemoryToolApprovalStore store, PermissionService perm, Instant now) {
        var service = new ToolApprovalService();
        service.store = store;
        service.permissionService = perm;
        service.publicUrlConfiguration = new PublicUrlConfiguration("https://app.example.com");
        service.clock = Clock.fixed(now, ZoneOffset.UTC);
        return service;
    }

    private static ToolApprovalRecord sessionApproval(String approvalId, String sessionId, String userId, String a2aTaskId) {
        var now = ZonedDateTime.ofInstant(BASE_TIME, ZoneOffset.UTC);
        var r = new ToolApprovalRecord();
        r.approvalId = approvalId;
        r.hostType = ApprovalHostType.SESSION;
        r.hostId = sessionId;
        r.sessionId = sessionId;
        r.a2aTaskId = a2aTaskId;
        r.agentId = "agt_chat";
        r.initiatorUserId = userId;
        r.expectedApproverId = userId;
        r.callId = "call_1";
        r.toolName = "billing_RefundService_issueRefund";
        r.toolSourceType = "api";
        r.toolNamespace = "billing/RefundService";
        r.canonicalArgsJson = "{\"order_id\":\"ORD-1\"}";
        r.argsSha256 = "sha256_expected";
        r.status = ToolApprovalStatus.PENDING;
        r.executionState = ToolExecutionState.NOT_STARTED;
        r.onWaitTimeout = ApprovalWaitTimeoutAction.TERMINATE_TIMEOUT;
        r.createdAt = now;
        r.updatedAt = now;
        return r;
    }

    private static ToolApprovalCheckpointRecord sessionCheckpoint(ToolApprovalRecord approval) {
        var cp = new ToolApprovalCheckpointRecord();
        cp.hostType = approval.hostType;
        cp.hostId = approval.hostId;
        cp.sessionId = approval.sessionId;
        cp.a2aTaskId = approval.a2aTaskId;
        cp.sessionTurnId = "turn-1";
        cp.sessionCommandMode = "USER_INPUT";
        cp.approvalId = approval.approvalId;
        cp.checkpointVersion = 1;
        cp.originalInput = "refund order";
        cp.agentPersistenceJson = "{\"messages\":[]}";
        cp.harnessStateJson = "{}";
        cp.definitionSnapshotJson = "{}";
        cp.pendingCallJson = "{\"id\":\"call_1\",\"type\":\"function\",\"function\":{\"name\":\"billing_RefundService_issueRefund\",\"arguments\":\"{\\\"order_id\\\":\\\"ORD-1\\\"}\"}}";
        cp.remainingCallsJson = "[]";
        cp.runtimeVariablesJson = "{}";
        cp.turnsUsed = 1;
        cp.activeElapsedMs = 500L;
        cp.pausedAt = approval.createdAt;
        cp.resumeState = CheckpointResumeState.WAITING;
        cp.resumeEpoch = 0L;
        cp.resumeAttempts = 0;
        cp.createdAt = approval.createdAt;
        cp.updatedAt = approval.createdAt;
        return cp;
    }

    private static ToolApprovalWebServiceImpl webServiceFor(ToolApprovalService service, String userId, String keyId) {
        var web = new ToolApprovalWebServiceImpl();
        web.approvalService = service;
        web.publicUrlConfiguration = service.publicUrlConfiguration;
        var ctx = mock(WebContext.class);
        var req = mock(Request.class);
        when(req.clientIP()).thenReturn("10.0.0.1");
        when(ctx.request()).thenReturn(req);
        when(ctx.get(AuthContext.USER_ID_KEY)).thenReturn(userId);
        when(ctx.get(AuthContext.KEY_ID_KEY)).thenReturn(keyId);
        when(ctx.get(AuthContext.HUMAN_SESSION_KEY)).thenReturn(keyId == null && userId != null ? Boolean.TRUE : Boolean.FALSE);
        web.webContext = ctx;
        return web;
    }

    @Test
    void t29FixedApprovalPageFourStatesAndCapabilityTokenOverlay() {
        var store = new InMemoryToolApprovalStore();
        var perm = mock(PermissionService.class);
        when(perm.isAdmin("admin-1")).thenReturn(Boolean.TRUE);
        var service = newService(store, perm, BASE_TIME);
        var approval = sessionApproval("apr_t29", "sess_29", "owner-1", null);
        service.parkInCurrentTransaction(approval, sessionCheckpoint(approval));

        var unauth = webServiceFor(service, null, null);
        assertThrows(UnauthorizedException.class, () -> unauth.get("apr_t29"));

        var stranger = webServiceFor(service, "other-user", null);
        var strangerEx = assertThrows(ToolApprovalException.class, () -> stranger.get("apr_t29"));
        assertEquals(HTTPStatus.FORBIDDEN, strangerEx.status());

        var admin = webServiceFor(service, "admin-1", null);
        var adminView = admin.get("apr_t29");
        assertEquals("apr_t29", adminView.approvalId);
        assertFalse(adminView.canDecide);
        var decideReq = new ApprovalDecisionRequest();
        decideReq.decision = ApprovalDecisionActionView.APPROVE;
        var adminDecideEx = assertThrows(ToolApprovalException.class, () -> admin.decide("apr_t29", decideReq));
        assertEquals(HTTPStatus.FORBIDDEN, adminDecideEx.status());

        var owner = webServiceFor(service, "owner-1", null);
        var ownerView = owner.get("apr_t29");
        assertTrue(ownerView.canDecide);
        var issued = service.issueCapabilityUrl("apr_t29",
                new ToolApprovalService.CallerIdentity("owner-1", true, null, "10.0.0.1"), false, 3600, "WEB");
        var rawToken = issued.authUrl().substring(issued.authUrl().indexOf("#t=") + 3);

        var previewReq = new PreviewApprovalRequest();
        previewReq.token = rawToken;
        var preview = owner.preview("apr_t29", previewReq);
        assertEquals("apr_t29", preview.approvalId);

        var badDecide = new ApprovalDecisionRequest();
        badDecide.decision = ApprovalDecisionActionView.APPROVE;
        badDecide.token = "cap_wrong_token";
        var badEx = assertThrows(ToolApprovalException.class, () -> owner.decide("apr_t29", badDecide));
        assertEquals(HTTPStatus.GONE, badEx.status());

        var goodDecide = new ApprovalDecisionRequest();
        goodDecide.decision = ApprovalDecisionActionView.APPROVE;
        goodDecide.token = rawToken;
        var resp = owner.decide("apr_t29", goodDecide);
        assertEquals("APPROVED", resp.status.name());
        assertEquals(ApprovalChannel.CAPABILITY_URL_AUTHED, store.findApproval("apr_t29").orElseThrow().decidedChannel);
    }

    @Test
    void t30SessionTurnSlotReleaseMessageGuardWebBridgeAndCancelCleanup() {
        var store = new InMemoryToolApprovalStore();
        var service = newService(store, null, BASE_TIME);
        var approval = sessionApproval("apr_t30", "sess_30", "owner-1", null);
        service.parkInCurrentTransaction(approval, sessionCheckpoint(approval));

        var turnRegistry = mock(TurnStateRegistry.class);
        when(turnRegistry.listener(eq("sess_30"), eq("owner-1"), any(), any())).thenCallRealMethod();
        var listener = turnRegistry.listener("sess_30", "owner-1", () -> false, () -> true);
        listener.onStatusChange(StatusChangeEvent.of("sess_30", SessionStatus.WAITING_APPROVAL));
        verify(turnRegistry).clear("sess_30");

        var cmdHelper = new SessionCommandApprovalHelper(service, null);
        assertThrows(ConflictException.class, () -> cmdHelper.requireNotWaitingApproval("sess_30"));

        var webBridge = new SessionWebApprovalBridge(service, service.publicUrlConfiguration);
        assertTrue(webBridge.isWaitingApproval("sess_30"));
        assertNotNull(webBridge.pendingView("sess_30"));
        assertThrows(ConflictException.class, () -> webBridge.requireNotWaitingApproval("sess_30"));

        var req = new ApproveToolCallRequest();
        req.callId = "call_1";
        req.decision = ApprovalDecision.APPROVE;
        var webCtx = mock(WebContext.class);
        var httpReq = mock(Request.class);
        when(webCtx.request()).thenReturn(httpReq);
        when(webCtx.get(AuthContext.USER_ID_KEY)).thenReturn("owner-1");
        when(webCtx.get(AuthContext.HUMAN_SESSION_KEY)).thenReturn(Boolean.TRUE);
        assertTrue(webBridge.tryDecide("sess_30", req, webCtx));
        assertEquals(ToolApprovalStatus.APPROVED, store.findApproval("apr_t30").orElseThrow().status);

        var approval2 = sessionApproval("apr_t30_b", "sess_30b", "owner-1", null);
        service.parkInCurrentTransaction(approval2, sessionCheckpoint(approval2));
        assertTrue(cmdHelper.cancelPending("sess_30b", "session closed"));
        assertEquals(ToolApprovalStatus.CANCELLED, store.findApproval("apr_t30_b").orElseThrow().status);
    }

    @Test
    void t31CrossPodRoutingAndPostEvictionLocalRebuild() {
        var store = new InMemoryToolApprovalStore();
        var approval = sessionApproval("apr_t31", "sess_31", "owner-1", null);
        approval.status = ToolApprovalStatus.APPROVED;
        var cp = sessionCheckpoint(approval);
        cp.resumeState = CheckpointResumeState.CLAIMED;
        cp.resumeEpoch = 2L;
        cp.resumeOwnerPod = "pod-a";
        store.insertApproval(approval);
        store.upsertCheckpoint(cp);

        var ownership = mock(SessionOwnershipRegistry.class);
        when(ownership.getHostname()).thenReturn("pod-a");
        when(ownership.getOwner("sess_31")).thenReturn("pod-b");
        var pgQueue = mock(PgCommandQueue.class);
        var adapter = new SessionApprovalHostAdapter();
        adapter.ownershipRegistry = ownership;
        adapter.pgCommandQueue = pgQueue;
        adapter.toolApprovalStore = store;

        adapter.resume(cp, approval);
        var cmdCaptor = ArgumentCaptor.forClass(SessionCommand.class);
        verify(pgQueue).publish(cmdCaptor.capture(), eq("pod-b"));
        assertEquals(CommandType.RESUME_APPROVAL, cmdCaptor.getValue().type());
        assertEquals("sess_31", cmdCaptor.getValue().sessionId());

        when(ownership.getOwner("sess_31")).thenReturn(null);
        var sessionManager = mock(AgentSessionManager.class);
        var session = mock(InProcessAgentSession.class);
        when(sessionManager.hasLocalSession("sess_31")).thenReturn(Boolean.FALSE);
        when(sessionManager.getSession("sess_31", null, "owner-1")).thenReturn(session);
        when(session.enqueueApprovalResume(any(), eq("turn-1"))).thenReturn(Boolean.TRUE);
        adapter.sessionManager = sessionManager;

        try {
            adapter.resume(cp, approval);
            verify(ownership).claimOrRenew("sess_31");
            verify(sessionManager).getSession("sess_31", null, "owner-1");
            verify(session).enqueueApprovalResume(any(), eq("turn-1"));
        } finally {
            adapter.shutdown();
        }
    }

    @Test
    void e1DecideByHostCallRejectsDigestMismatch() {
        var store = new InMemoryToolApprovalStore();
        var service = newService(store, null, BASE_TIME);
        var approval = sessionApproval("apr_e1", "sess_e1", "owner-1", null);
        service.parkInCurrentTransaction(approval, sessionCheckpoint(approval));

        var ex = assertThrows(ToolApprovalException.class, () ->
                service.decideByHostCall(ApprovalHostType.SESSION, "sess_e1", "call_1",
                        new ToolApprovalService.DecideCommand(true, null, null, null, "sha256_tampered", ApprovalChannel.USER_SESSION),
                        new ToolApprovalService.CallerIdentity("owner-1", true, null, null)));
        assertEquals(HTTPStatus.CONFLICT, ex.status());
        assertEquals("ARGS_DIGEST_MISMATCH", ex.errorCode());
        assertEquals(ToolApprovalStatus.PENDING, store.findApproval("apr_e1").orElseThrow().status);
    }
}
