package ai.core.server.run;

import ai.core.agent.Agent;
import ai.core.agent.ExecutionContext;
import ai.core.agent.NodeStatus;
import ai.core.event.EventStore;
import ai.core.event.EventTypes;
import ai.core.event.NewEvent;
import ai.core.llm.LLMProvider;
import ai.core.llm.domain.FunctionCall;
import ai.core.sandbox.Sandbox;
import ai.core.server.apiuser.PermissionService;
import ai.core.server.approval.ApprovalHostType;
import ai.core.server.approval.ApprovalWaitTimeoutAction;
import ai.core.server.approval.CheckpointResumeState;
import ai.core.server.approval.InMemoryToolApprovalStore;
import ai.core.server.approval.ToolApprovalCheckpointRecord;
import ai.core.server.approval.ToolApprovalRecord;
import ai.core.server.approval.ToolApprovalService;
import ai.core.server.approval.ToolApprovalStatus;
import ai.core.server.approval.ToolExecutionState;
import ai.core.server.artifact.ArtifactSink;
import ai.core.server.artifact.PublicUrlConfiguration;
import ai.core.server.domain.AgentBudgetConfig;
import ai.core.server.domain.AgentDefinition;
import ai.core.server.domain.AgentRun;
import ai.core.server.domain.AgentRunRequestRecord;
import ai.core.server.domain.RunStatus;
import ai.core.server.domain.SessionAttachmentRefRepository;
import ai.core.server.domain.TriggerType;
import ai.core.server.event.AgentRunLifecycleTransitions;
import ai.core.server.file.FileService;
import ai.core.server.sandbox.SandboxLifecycle;
import ai.core.server.trace.TraceStore;
import ai.core.server.trace.domain.Trace;
import ai.core.tool.ToolCall;
import ai.core.tool.ToolCallResult;
import ai.core.tool.approval.AgentHarnessSnapshot;
import ai.core.tool.approval.AgentPauseState;
import ai.core.tool.approval.PendingToolApproval;
import ai.core.tool.registry.ListToolProvider;
import ai.core.tool.registry.ToolRegistryFactory;
import core.framework.db.Database;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.ZonedDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Unit tests for AGENT_RUN approval lifecycle, SQL guard matrices, sync call handoff,
 * harness resume budgets, sandbox idempotency, and cross-version checkpoints.
 *
 * @author Stephen
 */
class AgentRunAndAsyncApprovalTest {
    private static ToolApprovalRecord pendingRecord(String approvalId, String runId, String userId) {
        var r = new ToolApprovalRecord();
        r.approvalId = approvalId;
        r.hostType = ApprovalHostType.AGENT_RUN;
        r.hostId = runId;
        r.runId = runId;
        r.agentId = "agt_1";
        r.initiatorUserId = userId;
        r.expectedApproverId = userId;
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
        cp.approvalId = approval.approvalId;
        cp.checkpointVersion = 1;
        cp.originalInput = "refund ORD-1";
        cp.agentPersistenceJson = "{\"messages\":[]}";
        cp.harnessStateJson = "{\"originalQuery\":\"refund ORD-1\",\"turnsUsed\":2,\"activeElapsedMs\":5000,\"futureUnknownField\":123}";
        cp.definitionSnapshotJson = "{\"id\":\"agt_1\",\"name\":\"billing\"}";
        cp.pendingCallJson = "{\"id\":\"call_1\",\"type\":\"function\",\"function\":{\"name\":\"refund_order\",\"arguments\":\"{\\\"order_id\\\":\\\"ORD-1\\\"}\"}}";
        cp.remainingCallsJson = "[]";
        cp.runtimeVariablesJson = "{}";
        cp.resumeState = CheckpointResumeState.WAITING;
        cp.createdAt = approval.createdAt;
        cp.updatedAt = approval.updatedAt;
        return cp;
    }

    @Test
    void parkForApprovalEmitsWaitingEventWithPageUrlAndNoPlaintextTokenAndBuildsPausedTranscript() {
        var runStore = mock(AgentRunStore.class);
        var eventStore = mock(EventStore.class);
        var approvalService = new ToolApprovalService();
        approvalService.store = new InMemoryToolApprovalStore();
        approvalService.publicUrlConfiguration = new PublicUrlConfiguration("https://app.example.com");

        var transitions = new AgentRunLifecycleTransitions();
        transitions.agentRunStore = runStore;
        transitions.eventStore = eventStore;
        transitions.setToolApprovalService(approvalService);

        var run = new AgentRun();
        run.id = "run_park_1";
        run.agentId = "agt_1";
        run.userId = "user_1";
        run.status = RunStatus.RUNNING;
        when(runStore.markWaitingApproval(any(AgentRun.class))).thenReturn(Boolean.TRUE);

        var approval = pendingRecord("apr_park_1", "run_park_1", "user_1");
        assertTrue(transitions.parkForApprovalInTransaction(run, approval, checkpointRecord(approval),
                approvalService.approvalPageUrl(approval.approvalId), approvalService));
        assertEquals(RunStatus.WAITING_APPROVAL, run.status);

        var eventCaptor = ArgumentCaptor.forClass(NewEvent.class);
        verify(eventStore).append(eventCaptor.capture());
        assertEquals(EventTypes.AGENT_RUN_WAITING_FOR_INPUT, eventCaptor.getValue().type());
        assertEquals("https://app.example.com/approvals/apr_park_1", eventCaptor.getValue().payload().get("approvalPageUrl"));
        assertFalse(eventCaptor.getValue().payload().toString().contains("cap_"));

        var ctx = ExecutionContext.empty();
        var pending = new PendingToolApproval("call_1", "refund_order", "api", "billing/Refund",
                "billing/Refund", "ref1", "{\"order_id\":\"ORD-1\"}", "sha_1", null, 86400, "TERMINATE_TIMEOUT", null);
        ctx.setPauseState(new AgentPauseState(pending, FunctionCall.of("call_1", "function", "refund_order", "{\"order_id\":\"ORD-1\"}")));
        var agent = Agent.builder().name("billing").llmProvider(mock(LLMProvider.class)).build();
        agent.setExecutionContext(ctx);
        agent.updateNodeStatus(NodeStatus.WAITING_FOR_USER_APPROVAL);

        var transcript = AgentTranscriptBuilder.fromPausedAgent(agent, "apr_park_1", null);
        assertEquals(1, transcript.size());
        assertEquals("WAIT_USER_APPROVAL", transcript.getFirst().status);
        assertFalse(transcript.getFirst().result.contains("cap_"));
    }

    @Test
    void syncCallAwaitRunReturnsWaitingApprovalWithAuthUrlAndStopByTraceCancelsWaitingRun() {
        var runStore = mock(AgentRunStore.class);
        var runner = mock(AgentRunner.class);
        var perm = mock(PermissionService.class);
        var traceStore = mock(TraceStore.class);
        var publicUrls = new PublicUrlConfiguration("https://app.example.com");

        var approvalService = new ToolApprovalService();
        approvalService.store = new InMemoryToolApprovalStore();
        approvalService.publicUrlConfiguration = publicUrls;

        var approval = pendingRecord("apr_call_1", "run_call_1", "user_1");
        approvalService.parkInCurrentTransaction(approval, checkpointRecord(approval));

        var waitingRun = new AgentRun();
        waitingRun.id = "run_call_1";
        waitingRun.agentId = "agt_1";
        waitingRun.userId = "user_1";
        waitingRun.status = RunStatus.WAITING_APPROVAL;
        waitingRun.triggeredBy = TriggerType.MANUAL;
        waitingRun.traceId = "trace_1";
        when(runStore.get("run_call_1")).thenReturn(Optional.of(waitingRun));

        var service = new AgentRunService();
        service.agentRunStore = runStore;
        service.agentRunner = runner;
        service.permissionService = perm;
        service.traceStore = traceStore;
        service.publicUrlConfiguration = publicUrls;
        service.setToolApprovalService(approvalService);

        var callResp = service.awaitRun("run_call_1", 60);
        assertEquals("WAITING_APPROVAL", callResp.status.name());
        assertNotNull(callResp.pendingApproval);
        assertEquals("https://app.example.com/approvals/apr_call_1", callResp.pendingApproval.approvalPageUrl);
        assertTrue(callResp.pendingApproval.authUrl.startsWith("https://app.example.com/approvals/apr_call_1#t=cap_"));
        assertNull(service.get("run_call_1", "user_1").pendingApproval.authUrl);

        when(perm.isAdmin("admin_1")).thenReturn(Boolean.TRUE);
        var trace = new Trace();
        trace.traceId = "trace_1";
        trace.sessionId = "run:run_call_1";
        when(traceStore.findByTraceId("trace_1")).thenReturn(trace);
        service.stopByTrace("trace_1", "admin_1");
        verify(runner).cancel("run_call_1");
    }

    @Test
    void pgAgentRunStoreFollowsExactGuardMatrix() {
        var db = mock(Database.class);
        when(db.execute(anyString(), any(Object[].class))).thenReturn(1);
        var runStore = new PgAgentRunStore();
        runStore.database = db;
        var now = ZonedDateTime.now();
        var run = new AgentRun();
        run.id = "r1";
        run.status = RunStatus.COMPLETED;
        runStore.replaceIfUnfinished(run);
        runStore.reconcileIfUnfinished("r1", true, "ok", null, now);
        runStore.cancelIfUnfinished("r1", now);
        runStore.failIfUnfinished("r1", "err", now);
        runStore.markWaitingApproval("r1");
        runStore.claimRunningFromWaiting("r1");
        runStore.expireWaitingApproval("r1", "timeout", now);

        var sqlCaptor = ArgumentCaptor.forClass(String.class);
        var paramCaptor = ArgumentCaptor.forClass(Object[].class);
        verify(db, times(7)).execute(sqlCaptor.capture(), paramCaptor.capture());

        var sqls = sqlCaptor.getAllValues();
        var params = paramCaptor.getAllValues();
        assertTrue(sqls.get(0).endsWith("WHERE id = ? AND status IN (?, ?)"));
        assertTrue(sqls.get(1).endsWith("WHERE id = ? AND status IN (?, ?)"));
        assertTrue(sqls.get(2).endsWith("WHERE id = ? AND status IN (?, ?, ?)"));
        assertEquals("WAITING_APPROVAL", params.get(2)[params.get(2).length - 1]);
        assertTrue(sqls.get(3).endsWith("WHERE id = ? AND status IN (?, ?, ?)"));
        assertEquals("WAITING_APPROVAL", params.get(3)[params.get(3).length - 1]);
        assertEquals("RUNNING", params.get(4)[2]);
        assertEquals("WAITING_APPROVAL", params.get(5)[2]);
        assertEquals("WAITING_APPROVAL", params.get(6)[4]);
    }

    @Test
    void idempotencyStoreSkipsWaitingApprovalRowsOnReplaceAndDelete() {
        var idemDb = mock(Database.class);
        when(idemDb.execute(anyString(), any(Object[].class))).thenReturn(1);
        var idemStore = new PgAgentRunIdempotencyStore();
        idemStore.database = idemDb;
        var now = ZonedDateTime.now();
        var req = new AgentRunRequestRecord();
        req.id = "req_1";
        req.callerUserId = "u1";
        req.agentId = "agt_1";
        req.idempotencyKey = "k1";
        req.payloadHash = "h1";
        req.runId = "r1";
        req.createdAt = now;
        req.expiresAt = now;
        idemStore.replaceIfExpired(req, now);
        idemStore.deleteExpired(now);
        var idemSql = ArgumentCaptor.forClass(String.class);
        var idemParams = ArgumentCaptor.forClass(Object[].class);
        verify(idemDb, times(2)).execute(idemSql.capture(), idemParams.capture());
        for (var sql : idemSql.getAllValues()) {
            assertTrue(sql.contains("r.status = ?"));
            assertFalse(sql.contains("'"));
        }
        assertEquals(RunStatus.WAITING_APPROVAL.name(), idemParams.getAllValues().get(0)[idemParams.getAllValues().get(0).length - 1]);
        assertEquals(RunStatus.WAITING_APPROVAL.name(), idemParams.getAllValues().get(1)[idemParams.getAllValues().get(1).length - 1]);
    }

    @Test
    void harnessBudgetResumeAndSandboxReattachAreContinuousAndIdempotent() {
        var definition = new AgentDefinition();
        definition.id = "agt_1";
        definition.name = "budgeted";
        definition.budgetConfig = new AgentBudgetConfig();
        definition.budgetConfig.maxTimeSeconds = 120L;
        definition.budgetConfig.maxTokens = 1000L;
        definition.budgetConfig.maxCostUsd = 1.0;

        var snapshot = new AgentHarnessSnapshot(
                "query", "partial", 2, 40_000L, List.of(), 0L, 0L, 0L, 0L, 0, false,
                Map.of(), Map.of(), null,
                new AgentHarnessSnapshot.BudgetUsageSnapshot(40_000L, 200L, 100L, 0L, 250_000L, 0L));

        var ctx = ExecutionContext.builder().userId("u1").build();
        var builder = Agent.builder().name("budgeted").llmProvider(mock(LLMProvider.class)).executionContext(ctx);
        AgentHarnessAssembler.applyForResume(builder, definition, ctx, null, null, snapshot);
        var budget = ctx.getRunBudget();
        assertNotNull(budget);
        assertTrue(budget.time().remainingMillis() <= 81_000L && budget.time().remainingMillis() >= 75_000L);
        assertEquals(700L, budget.tokens().remainingTokens());
        assertEquals(750_000L, budget.cost().remainingMicros());

        ctx.sandbox(mock(Sandbox.class));
        var agent = builder.build();
        var lc = new SandboxLifecycle(mock(FileService.class), mock(ArtifactSink.class),
                new PublicUrlConfiguration("https://app.example.com"), mock(SessionAttachmentRefRepository.class));
        lc.ensureAttachedForResume(agent, ctx);
        lc.ensureAttachedForResume(agent, ctx);
        assertEquals(1L, agent.getToolCalls().stream().filter(t -> "submit_artifacts".equals(t.getName())).count());
    }

    @Test
    void crossVersionCheckpointMissingToolFailClosedAndIsRunningNoCutoff() {
        var approvalStore = new InMemoryToolApprovalStore();
        var approval = pendingRecord("apr_missing", "run_missing", "u1");
        approval.status = ToolApprovalStatus.APPROVED;
        approvalStore.insertApproval(approval);
        var cp = checkpointRecord(approval);
        var decodedHarness = AgentRunApprovalCheckpointCodec.decodeHarness(cp);
        assertEquals("refund ORD-1", decodedHarness.originalQuery());
        assertEquals(2, decodedHarness.turnsUsed());

        var ctx = ExecutionContext.builder().userId("u1").build();
        var emptyRegistry = ToolRegistryFactory.createEmpty();
        emptyRegistry.registerProvider(new ListToolProvider("other", List.of(new StubOtherTool())));
        ctx.setToolRegistry(emptyRegistry);
        var agent = Agent.builder().name("billing").llmProvider(mock(LLMProvider.class)).executionContext(ctx).build();
        agent.setExecutionContext(ctx);

        var resumeInput = AgentRunApprovalCheckpointCodec.buildResumeInput(cp, approval, agent, approvalStore);
        assertFalse(resumeInput.approved());
        assertTrue(resumeInput.rejectionReason().contains("TOOL_UNAVAILABLE_ON_RESUME"));
        assertEquals(ToolExecutionState.SKIPPED, approvalStore.findApproval("apr_missing").orElseThrow().executionState);

        var runStore = mock(AgentRunStore.class);
        when(runStore.findOne(any(AgentRunQuery.class))).thenAnswer(inv -> {
            AgentRunQuery q = inv.getArgument(0);
            return q.status == RunStatus.WAITING_APPROVAL && q.from == null ? Optional.of(new AgentRun()) : Optional.empty();
        });
        var runner = new AgentRunner();
        runner.agentRunStore = runStore;
        assertTrue(runner.isRunning("agt_1", "sched_1"));
    }

    private static final class StubOtherTool extends ToolCall {
        StubOtherTool() {
            super("other_tool", "desc", List.of());
        }

        @Override
        public ToolCallResult execute(String arguments) {
            return ToolCallResult.completed("ok");
        }
    }
}
