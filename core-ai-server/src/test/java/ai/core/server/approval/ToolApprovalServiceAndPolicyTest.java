package ai.core.server.approval;

import ai.core.api.server.approval.ApprovalDecisionActionView;
import ai.core.api.server.approval.ApprovalDecisionRequest;
import ai.core.api.server.approval.ResumeApprovalRequest;
import ai.core.llm.domain.FunctionCall;
import ai.core.mcp.client.McpClientManager;
import ai.core.server.apiuser.PermissionService;
import ai.core.server.artifact.PublicUrlConfiguration;
import ai.core.server.domain.ToolRef;
import ai.core.server.domain.ToolRegistryEntry;
import ai.core.server.domain.ToolSourceType;
import ai.core.server.domain.ToolType;
import ai.core.server.run.AgentRunStore;
import ai.core.server.web.auth.AuthContext;
import ai.core.tool.ToolCall;
import ai.core.tool.ToolCallResult;
import ai.core.tool.approval.ToolApprovalMode;
import ai.core.tool.approval.ToolApprovalPolicy;
import ai.core.tool.mcp.McpToolCall;
import core.framework.api.http.HTTPStatus;
import core.framework.web.Request;
import core.framework.web.WebContext;
import core.framework.web.exception.UnauthorizedException;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Unit tests for approval policy resolution, Q2/Channel-B authorization, long-wait token decoupling,
 * concurrency CAS, dispatcher reaping, cleanup red line, and delegated business approval.
 *
 * @author Stephen
 */
class ToolApprovalServiceAndPolicyTest {
    private static final Instant BASE_TIME = Instant.parse("2026-12-25T10:00:00Z");

    private static ToolApprovalService newService(InMemoryToolApprovalStore store, PermissionService perm,
                                                  AgentRunStore runStore, Instant now) {
        var service = new ToolApprovalService();
        service.store = store;
        service.permissionService = perm;
        service.agentRunStore = runStore;
        service.publicUrlConfiguration = new PublicUrlConfiguration("https://app.example.com");
        service.clock = Clock.fixed(now, ZoneOffset.UTC);
        return service;
    }

    private static ToolApprovalRecord sampleApproval(String approvalId, String hostId, String approverId,
                                                     ZonedDateTime createdAt, ZonedDateTime waitExpiresAt) {
        var r = new ToolApprovalRecord();
        r.approvalId = approvalId;
        r.hostType = ApprovalHostType.AGENT_RUN;
        r.hostId = hostId;
        r.runId = hostId;
        r.agentId = "agt_1";
        r.initiatorUserId = approverId;
        r.expectedApproverId = approverId;
        r.callId = "call_1";
        r.toolName = "billing_RefundService_issueRefund";
        r.toolSourceType = "api";
        r.toolNamespace = "billing/RefundService";
        r.canonicalArgsJson = "{\"order_id\":\"ORD-1\"}";
        r.argsSha256 = "sha256_abc";
        r.status = ToolApprovalStatus.PENDING;
        r.executionState = ToolExecutionState.NOT_STARTED;
        r.waitExpiresAt = waitExpiresAt;
        r.onWaitTimeout = ApprovalWaitTimeoutAction.TERMINATE_TIMEOUT;
        r.createdAt = createdAt;
        r.updatedAt = createdAt;
        return r;
    }

    private static ToolApprovalCheckpointRecord sampleCheckpoint(ToolApprovalRecord approval) {
        var cp = new ToolApprovalCheckpointRecord();
        cp.hostType = approval.hostType;
        cp.hostId = approval.hostId;
        cp.runId = approval.runId;
        cp.sessionId = approval.sessionId;
        cp.approvalId = approval.approvalId;
        cp.checkpointVersion = 1;
        cp.originalInput = "please refund";
        cp.agentPersistenceJson = "{\"messages\":[]}";
        cp.harnessStateJson = "{}";
        cp.definitionSnapshotJson = "{}";
        cp.pendingCallJson = "{}";
        cp.remainingCallsJson = "[]";
        cp.runtimeVariablesJson = "{}";
        cp.turnsUsed = 1;
        cp.activeElapsedMs = 1500L;
        cp.pausedAt = approval.createdAt;
        cp.resumeState = CheckpointResumeState.WAITING;
        cp.resumeEpoch = 0L;
        cp.resumeAttempts = 0;
        cp.createdAt = approval.createdAt;
        cp.updatedAt = approval.createdAt;
        return cp;
    }

    private static ToolApprovalWebServiceImpl mockApiKeyWebService(ToolApprovalService service, String userId, String keyId) {
        var web = new ToolApprovalWebServiceImpl();
        web.approvalService = service;
        web.publicUrlConfiguration = service.publicUrlConfiguration;
        web.webContext = mock(WebContext.class);
        var req = mock(Request.class);
        when(web.webContext.request()).thenReturn(req);
        when(req.clientIP()).thenReturn("10.0.1.10");
        when(web.webContext.get(AuthContext.USER_ID_KEY)).thenReturn(userId);
        when(web.webContext.get(AuthContext.HUMAN_SESSION_KEY)).thenReturn(null);
        when(web.webContext.get(AuthContext.KEY_ID_KEY)).thenReturn(keyId);
        return web;
    }

    private static void attemptDecide(CountDownLatch gate, ToolApprovalService service,
                                      ToolApprovalService.CallerIdentity owner, boolean approve,
                                      AtomicInteger successes, AtomicInteger conflicts) {
        try {
            gate.await();
            service.decide("apr_race", new ToolApprovalService.DecideCommand(approve, "race", null, null, null, null), owner);
            successes.incrementAndGet();
        } catch (ToolApprovalException e) {
            if (e.status() == HTTPStatus.CONFLICT) conflicts.incrementAndGet();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @Test
    void unconfiguredToolsProduceAutoAllPolicy() {
        var ref = ToolRef.of("api-operation:billing:RefundService:issueRefund", ToolSourceType.API);
        var policy = AgentToolApprovalPolicyResolver.resolve(List.of(ref), List.of());
        assertEquals(ToolApprovalPolicy.AUTO_ALL, policy);
        assertTrue(policy.isEmpty());
    }

    @Test
    void policyResolverMatchesMcpByServerNameNotLabelAndMergesConflictingRulesFailClosed() {
        var mcpEntry = new ToolRegistryEntry();
        mcpEntry.id = "config:payments-mcp";
        mcpEntry.name = "Friendly Payments Label";
        mcpEntry.type = ToolType.MCP;

        var singleRef = ToolRef.of("mcp-tool:config:payments-mcp:charge_card", ToolSourceType.MCP);
        singleRef.approvalMode = ToolApprovalMode.REQUIRE_APPROVAL;
        singleRef.approvalTokenTtlSeconds = 3600;
        singleRef.approvalWaitTimeoutSeconds = 7200;

        var fullServerRef = ToolRef.of("config:payments-mcp", ToolSourceType.MCP);
        fullServerRef.approvalMode = ToolApprovalMode.REQUIRE_APPROVAL;
        fullServerRef.approvalTokenTtlSeconds = 1800;
        fullServerRef.requireApprovalToolNames = List.of("charge_card", "void_charge");

        var apiRef = ToolRef.of("api-operation:billing-app:RefundService:issueRefund", ToolSourceType.API);
        apiRef.approvalMode = ToolApprovalMode.REQUIRE_APPROVAL;
        apiRef.approvalGuideUrl = "https://biz.example.com/guide";

        var policy = AgentToolApprovalPolicyResolver.resolve(List.of(singleRef, fullServerRef, apiRef), List.of(mcpEntry));
        var mcpMgr = mock(McpClientManager.class);
        var chargeTool = McpToolCall.builder().mcpClientManager(mcpMgr).name("charge_card").description("charge card")
                .serverName("payments-mcp").serverLabel("Friendly Payments Label").build();
        var readTool = McpToolCall.builder().mcpClientManager(mcpMgr).name("get_balance").description("get balance")
                .serverName("payments-mcp").serverLabel("Friendly Payments Label").build();
        var apiTool = new StubApiTool("billing_app_RefundService_issueRefund", "billing-app/RefundService");

        var chargeMatch = policy.match(chargeTool, FunctionCall.of("c1", "function", "charge_card", "{}"), "payments-mcp");
        assertTrue(chargeMatch.isPresent());
        assertEquals(1800, chargeMatch.get().tokenTtlSeconds());
        assertEquals(7200, chargeMatch.get().waitTimeoutSeconds());
        assertTrue(policy.match(readTool, FunctionCall.of("c2", "function", "get_balance", "{}"), "payments-mcp").isEmpty());

        var apiMatch = policy.match(apiTool, FunctionCall.of("c3", "function", apiTool.getName(), "{}"), apiTool.getNamespace());
        assertTrue(apiMatch.isPresent());
        assertEquals("https://biz.example.com/guide", apiMatch.get().businessGuideUrl());
    }

    @Test
    void enforcesQ2MandatoryLoginInitiatorMatchAdminReadOnlyAndMultiTokenRotation() {
        var store = new InMemoryToolApprovalStore();
        var perm = mock(PermissionService.class);
        when(perm.isAdmin("admin_1")).thenReturn(Boolean.TRUE);
        var service = newService(store, perm, null, BASE_TIME);

        var approval = sampleApproval("apr_q2", "run_q2", "user_owner", ZonedDateTime.ofInstant(BASE_TIME, ZoneOffset.UTC), null);
        service.parkInCurrentTransaction(approval, sampleCheckpoint(approval));

        var ownerHuman = new ToolApprovalService.CallerIdentity("user_owner", true, null, "10.0.0.1");
        var otherHuman = new ToolApprovalService.CallerIdentity("user_other", true, null, "10.0.0.2");
        var adminHuman = new ToolApprovalService.CallerIdentity("admin_1", true, null, "10.0.0.3");
        var anon = new ToolApprovalService.CallerIdentity(null, false, null, "10.0.0.4");

        var url1 = service.issueCapabilityUrl("apr_q2", ownerHuman, false, 3600, "AUTH_URL_API");
        var url2 = service.issueCapabilityUrl("apr_q2", ownerHuman, false, 3600, "AUTH_URL_API");
        var rawToken1 = url1.authUrl().substring(url1.authUrl().indexOf("#t=") + 3);
        var rawToken2 = url2.authUrl().substring(url2.authUrl().indexOf("#t=") + 3);

        assertFalse(store.tokens.values().stream().anyMatch(t -> t.tokenHash.contains("cap_")));
        assertNotEquals(rawToken1, rawToken2);
        assertEquals("apr_q2", service.preview("apr_q2", rawToken1, ownerHuman).approvalId);
        assertEquals("apr_q2", service.preview("apr_q2", rawToken2, ownerHuman).approvalId);

        assertThrows(UnauthorizedException.class, () -> service.preview("apr_q2", rawToken1, anon));
        assertEquals(HTTPStatus.FORBIDDEN, assertThrows(ToolApprovalException.class,
                () -> service.preview("apr_q2", rawToken1, otherHuman)).status());
        assertEquals("apr_q2", service.getForViewer("apr_q2", adminHuman).approvalId);
        assertEquals(HTTPStatus.FORBIDDEN, assertThrows(ToolApprovalException.class, () -> service.decide("apr_q2",
                new ToolApprovalService.DecideCommand(true, null, null, rawToken1, null, null), adminHuman)).status());

        var url3 = service.issueCapabilityUrl("apr_q2", ownerHuman, true, 3600, "AUTH_URL_API");
        var rawToken3 = url3.authUrl().substring(url3.authUrl().indexOf("#t=") + 3);
        assertEquals(HTTPStatus.GONE, assertThrows(ToolApprovalException.class,
                () -> service.preview("apr_q2", rawToken1, ownerHuman)).status());

        var decided = service.decide("apr_q2",
                new ToolApprovalService.DecideCommand(true, "approved", null, rawToken3, "sha256_abc", null), ownerHuman);
        assertEquals(ToolApprovalStatus.APPROVED, decided.status());
        assertEquals(HTTPStatus.GONE, assertThrows(ToolApprovalException.class, () -> service.decide("apr_q2",
                new ToolApprovalService.DecideCommand(true, null, null, rawToken3, null, null), ownerHuman)).status());
    }

    @Test
    void capabilityTokenExpiryAfter72HoursDoesNotKillApprovalAndFixedPageStillApproves() {
        var store = new InMemoryToolApprovalStore();
        var service = newService(store, mock(PermissionService.class), null, BASE_TIME);
        var approval = sampleApproval("apr_long", "run_long", "user_1", ZonedDateTime.ofInstant(BASE_TIME, ZoneOffset.UTC), null);
        service.parkInCurrentTransaction(approval, sampleCheckpoint(approval));

        var owner = new ToolApprovalService.CallerIdentity("user_1", true, null, "10.0.0.1");
        var issued = service.issueCapabilityUrl("apr_long", owner, false, 86400, "AUTH_URL_API");
        var rawToken = issued.authUrl().substring(issued.authUrl().indexOf("#t=") + 3);

        service.clock = Clock.fixed(BASE_TIME.plusSeconds(72 * 3600L), ZoneOffset.UTC);

        var expiryJob = new ToolApprovalExpiryJob();
        expiryJob.store = store;
        expiryJob.clock = service.clock;
        assertEquals(0, expiryJob.processExpired());

        var expiredErr = assertThrows(ToolApprovalException.class, () -> service.preview("apr_long", rawToken, owner));
        assertEquals(HTTPStatus.GONE, expiredErr.status());
        assertEquals(ToolApprovalException.TOKEN_EXPIRED, expiredErr.errorCode());
        assertTrue(expiredErr.extraJson().contains("\"approval_status\":\"PENDING\""));
        assertTrue(expiredErr.extraJson().contains("\"can_approve_logged_in\":true"));
        assertEquals(ToolApprovalStatus.PENDING, store.findApproval("apr_long").orElseThrow().status);

        var decided = service.decide("apr_long",
                new ToolApprovalService.DecideCommand(true, "back from vacation", null, null, null, null), owner);
        assertEquals(ToolApprovalStatus.APPROVED, decided.status());
        assertEquals(ApprovalChannel.USER_SESSION, store.findApproval("apr_long").orElseThrow().decidedChannel);
    }

    @Test
    void explicitWaitTimeoutHonorsTerminateAndRejectAndContinueActions() {
        var store = new InMemoryToolApprovalStore();
        var now = ZonedDateTime.ofInstant(BASE_TIME, ZoneOffset.UTC);
        var termApproval = sampleApproval("apr_t1", "run_t1", "u1", now, now.plusSeconds(600));
        termApproval.onWaitTimeout = ApprovalWaitTimeoutAction.TERMINATE_TIMEOUT;
        store.insertApproval(termApproval);
        store.upsertCheckpoint(sampleCheckpoint(termApproval));

        var contApproval = sampleApproval("apr_t2", "run_t2", "u1", now, now.plusSeconds(600));
        contApproval.onWaitTimeout = ApprovalWaitTimeoutAction.REJECT_AND_CONTINUE;
        store.insertApproval(contApproval);
        store.upsertCheckpoint(sampleCheckpoint(contApproval));

        var adapter = mock(ToolApprovalHostAdapter.class);
        when(adapter.hostType()).thenReturn(ApprovalHostType.AGENT_RUN);
        var wakeCount = new AtomicInteger();

        var job = new ToolApprovalExpiryJob();
        job.store = store;
        job.clock = Clock.fixed(BASE_TIME.plusSeconds(601), ZoneOffset.UTC);
        job.registerAdapter(adapter);
        job.setResumeWakeCallback(wakeCount::incrementAndGet);

        assertEquals(2, job.processExpired());
        assertEquals(ToolApprovalStatus.EXPIRED, store.findApproval("apr_t1").orElseThrow().status);
        assertEquals(CheckpointResumeState.CANCELLED, store.findCheckpoint(ApprovalHostType.AGENT_RUN, "run_t1").orElseThrow().resumeState);
        verify(adapter).onExplicitWaitTimeoutTerminate(store.findCheckpoint(ApprovalHostType.AGENT_RUN, "run_t1").orElseThrow(), termApproval);

        assertEquals(ToolApprovalStatus.EXPIRED, store.findApproval("apr_t2").orElseThrow().status);
        assertEquals(CheckpointResumeState.READY, store.findCheckpoint(ApprovalHostType.AGENT_RUN, "run_t2").orElseThrow().resumeState);
        assertEquals(1, wakeCount.get());
    }

    @Test
    void delegatedBusinessApprovalWithApiKeyAndExternalRefSucceedsAfter3DaysAndRejectsNonOwner() {
        var store = new InMemoryToolApprovalStore();
        var perm = mock(PermissionService.class);
        when(perm.ownsApiUser("biz_mgr", "sub_user_1")).thenReturn(Boolean.TRUE);
        var service = newService(store, perm, null, BASE_TIME);

        var approval = sampleApproval("apr_biz", "run_biz", "sub_user_1", ZonedDateTime.ofInstant(BASE_TIME, ZoneOffset.UTC), null);
        service.parkInCurrentTransaction(approval, sampleCheckpoint(approval));
        service.clock = Clock.fixed(BASE_TIME.plusSeconds(3 * 86400L), ZoneOffset.UTC);

        var strangerApi = new ToolApprovalService.CallerIdentity("other_biz", false, "key_other", "10.0.1.9");
        assertEquals(HTTPStatus.FORBIDDEN, assertThrows(ToolApprovalException.class, () -> service.decide("apr_biz",
                new ToolApprovalService.DecideCommand(true, null, "merchant_88:auth_001", null, null, null), strangerApi)).status());
        assertEquals(HTTPStatus.CONFLICT, assertThrows(ToolApprovalException.class, () -> service.decide("apr_biz",
                new ToolApprovalService.DecideCommand(true, null, "merchant_88:auth_001", null, "wrong_sha", null),
                new ToolApprovalService.CallerIdentity("biz_mgr", false, "key_biz", "10.0.1.10"))).status());

        var web = mockApiKeyWebService(service, "biz_mgr", "key_biz");
        var resumeReq = new ResumeApprovalRequest();
        resumeReq.externalRef = "merchant_88:auth_001";
        resumeReq.reason = "merchant approved";
        resumeReq.expectedArgsSha256 = "sha256_abc";
        var resp = web.resume("apr_biz", resumeReq);

        assertEquals("APPROVED", resp.status.name());
        assertEquals("merchant_88:auth_001", resp.decisionExternalRef);
        var saved = store.findApproval("apr_biz").orElseThrow();
        assertEquals(ApprovalChannel.API_KEY, saved.decidedChannel);
        assertEquals("key_biz", saved.decidedKeyId);
        assertTrue(store.tokens.isEmpty());

        var approval2 = sampleApproval("apr_biz_rej", "run_biz_2", "sub_user_1", ZonedDateTime.ofInstant(BASE_TIME, ZoneOffset.UTC), null);
        service.parkInCurrentTransaction(approval2, sampleCheckpoint(approval2));
        var rejectReq = new ApprovalDecisionRequest();
        rejectReq.decision = ApprovalDecisionActionView.REJECT;
        rejectReq.reason = "merchant declined";
        rejectReq.externalRef = "merchant_88:deny_002";
        var rejectResp = web.decide("apr_biz_rej", rejectReq);
        assertEquals("REJECTED", rejectResp.status.name());
        assertEquals("SKIPPED", rejectResp.executionState.name());
        assertEquals("merchant_88:deny_002", store.findApproval("apr_biz_rej").orElseThrow().decisionExternalRef);
    }

    @Test
    void concurrentDoubleClickApproveVsRejectAllowsExactlyOneWinner() throws Exception {
        var store = new InMemoryToolApprovalStore();
        var service = newService(store, mock(PermissionService.class), null, BASE_TIME);
        var approval = sampleApproval("apr_race", "run_race", "user_1", ZonedDateTime.ofInstant(BASE_TIME, ZoneOffset.UTC), null);
        service.parkInCurrentTransaction(approval, sampleCheckpoint(approval));

        var owner = new ToolApprovalService.CallerIdentity("user_1", true, null, "10.0.0.1");
        var gate = new CountDownLatch(1);
        var successes = new AtomicInteger();
        var conflicts = new AtomicInteger();
        var t1 = new Thread(() -> attemptDecide(gate, service, owner, true, successes, conflicts));
        var t2 = new Thread(() -> attemptDecide(gate, service, owner, false, successes, conflicts));
        t1.start();
        t2.start();
        gate.countDown();
        t1.join();
        t2.join();
        assertEquals(1, successes.get());
        assertEquals(1, conflicts.get());
    }

    @Test
    void dispatcherReaperMarksExecutingLeaseLossFailClosedAndSkipsCancelledRunOnClaim() {
        var store = new InMemoryToolApprovalStore();
        var now = ZonedDateTime.ofInstant(BASE_TIME, ZoneOffset.UTC);
        var approval = sampleApproval("apr_exec", "run_exec", "u1", now, null);
        approval.status = ToolApprovalStatus.APPROVED;
        approval.executionState = ToolExecutionState.EXECUTING;
        store.insertApproval(approval);

        var cp = sampleCheckpoint(approval);
        cp.resumeState = CheckpointResumeState.CLAIMED;
        cp.resumeOwnerPod = "pod-dead";
        cp.resumeEpoch = 1L;
        cp.resumeLeaseUntil = now.minusSeconds(10);
        store.upsertCheckpoint(cp);

        var failClosedRef = new AtomicReference<String>();
        var runStore = mock(AgentRunStore.class);
        when(runStore.claimRunningFromWaiting("run_cancelled")).thenReturn(Boolean.FALSE);

        var dispatcher = new ApprovalResumeDispatcher();
        dispatcher.store = store;
        dispatcher.agentRunStore = runStore;
        dispatcher.clock = Clock.fixed(BASE_TIME, ZoneOffset.UTC);
        dispatcher.registerAdapter(new RecordingHostAdapter(failClosedRef));

        dispatcher.reapExpiredClaims();
        assertEquals(ToolExecutionState.EXECUTION_UNKNOWN, store.findApproval("apr_exec").orElseThrow().executionState);
        assertEquals(CheckpointResumeState.FAILED, store.findCheckpoint(ApprovalHostType.AGENT_RUN, "run_exec").orElseThrow().resumeState);
        assertNotNull(failClosedRef.get());

        var cancelledApr = sampleApproval("apr_c", "run_cancelled", "u1", now, null);
        cancelledApr.status = ToolApprovalStatus.APPROVED;
        store.insertApproval(cancelledApr);
        var cancelledCp = sampleCheckpoint(cancelledApr);
        cancelledCp.resumeState = CheckpointResumeState.READY;
        store.upsertCheckpoint(cancelledCp);

        assertTrue(dispatcher.claimWithJointCas(new ToolApprovalStore.HostKey(ApprovalHostType.AGENT_RUN, "run_cancelled")).isEmpty());
        assertEquals(CheckpointResumeState.READY, store.findCheckpoint(ApprovalHostType.AGENT_RUN, "run_cancelled").orElseThrow().resumeState);
        dispatcher.shutdown();
    }

    @Test
    void cleanupJobNeverDeletesPendingApprovalsOrWaitingCheckpointsAndInboxListsAllHosts() {
        var store = new InMemoryToolApprovalStore();
        var thirtyDaysAgo = ZonedDateTime.ofInstant(BASE_TIME.minusSeconds(30 * 86400L), ZoneOffset.UTC);
        seedCleanupFixture(store, thirtyDaysAgo);

        var cleanupJob = new ToolApprovalCleanupJob();
        cleanupJob.store = store;
        cleanupJob.clock = Clock.fixed(BASE_TIME, ZoneOffset.UTC);
        var stats = cleanupJob.cleanup();

        assertEquals(1, stats.checkpointsCleaned());
        assertEquals(1, stats.tokensDeleted());
        assertTrue(store.findApproval("apr_p_run").isPresent());
        assertTrue(store.findApproval("apr_p_sess").isPresent());
        assertEquals("{\"messages\":[]}", store.findCheckpoint(ApprovalHostType.AGENT_RUN, "run_p").orElseThrow().agentPersistenceJson);
        assertEquals("{}", store.findCheckpoint(ApprovalHostType.AGENT_RUN, "run_done").orElseThrow().agentPersistenceJson);
        assertNull(store.tokens.get("tok_old"));

        var service = newService(store, mock(PermissionService.class), null, BASE_TIME);
        var inbox = service.listInbox(new ToolApprovalService.CallerIdentity("user_1", true, null, "127.0.0.1"),
                ToolApprovalStatus.PENDING, null, null, 50, 0);
        assertEquals(2L, inbox.total());
        assertEquals(2, inbox.items().size());
    }

    private void seedCleanupFixture(InMemoryToolApprovalStore store, ZonedDateTime thirtyDaysAgo) {
        var pendingRun = sampleApproval("apr_p_run", "run_p", "user_1", thirtyDaysAgo, null);
        store.insertApproval(pendingRun);
        store.upsertCheckpoint(sampleCheckpoint(pendingRun));

        var pendingSession = sampleApproval("apr_p_sess", "sess_p", "user_1", thirtyDaysAgo, null);
        pendingSession.hostType = ApprovalHostType.SESSION;
        pendingSession.runId = null;
        pendingSession.sessionId = "sess_p";
        store.insertApproval(pendingSession);

        var terminalRun = sampleApproval("apr_done", "run_done", "user_1", thirtyDaysAgo, null);
        terminalRun.status = ToolApprovalStatus.APPROVED;
        store.insertApproval(terminalRun);
        var terminalCp = sampleCheckpoint(terminalRun);
        terminalCp.resumeState = CheckpointResumeState.COMPLETED;
        terminalCp.agentPersistenceJson = "{\"messages\":[{\"role\":\"user\",\"content\":\"huge\"}]}";
        store.upsertCheckpoint(terminalCp);

        var oldToken = new ToolApprovalTokenRecord();
        oldToken.tokenId = "tok_old";
        oldToken.approvalId = "apr_done";
        oldToken.tokenHash = "hash_old";
        oldToken.issuedBy = "user_1";
        oldToken.issuedChannel = "AUTH_URL_API";
        oldToken.expiresAt = thirtyDaysAgo.plusHours(24);
        oldToken.createdAt = thirtyDaysAgo;
        store.insertToken(oldToken);
    }

    private static final class StubApiTool extends ToolCall {
        private final String ns;

        StubApiTool(String name, String namespace) {
            super(name, "api tool", List.of());
            this.ns = namespace;
        }

        @Override
        public String getSourceType() {
            return "api";
        }

        @Override
        public String getNamespace() {
            return ns;
        }

        @Override
        public ToolCallResult execute(String arguments) {
            return ToolCallResult.completed("ok");
        }
    }

    private static final class RecordingHostAdapter implements ToolApprovalHostAdapter {
        private final AtomicReference<String> failClosedRef;

        RecordingHostAdapter(AtomicReference<String> failClosedRef) {
            this.failClosedRef = failClosedRef;
        }

        @Override
        public ApprovalHostType hostType() {
            return ApprovalHostType.AGENT_RUN;
        }

        @Override
        public void resume(ToolApprovalCheckpointRecord c, ToolApprovalRecord a) {
        }

        @Override
        public void onExplicitWaitTimeoutTerminate(ToolApprovalCheckpointRecord c, ToolApprovalRecord a) {
        }

        @Override
        public void onExecutionUnknownFailClosed(ToolApprovalCheckpointRecord c, ToolApprovalRecord a, String error) {
            failClosedRef.set(error);
        }
    }
}
