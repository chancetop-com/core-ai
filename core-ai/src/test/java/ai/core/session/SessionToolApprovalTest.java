package ai.core.session;

import ai.core.a2a.A2AEventAdapter;
import ai.core.a2a.A2ATaskState;
import ai.core.agent.Agent;
import ai.core.agent.ExecutionContext;
import ai.core.agent.NodeStatus;
import ai.core.api.a2a.StreamResponse;
import ai.core.api.a2a.TaskState;
import ai.core.api.server.session.AgentEventListener;
import ai.core.api.server.session.ApprovalDecision;
import ai.core.api.server.session.SessionStatus;
import ai.core.api.server.session.StatusChangeEvent;
import ai.core.api.server.session.ToolApprovalRequestEvent;
import ai.core.api.server.session.TurnCompleteEvent;
import ai.core.llm.LLMProvider;
import ai.core.llm.LLMProviderConfig;
import ai.core.llm.domain.AssistantMessage;
import ai.core.llm.domain.CaptionImageRequest;
import ai.core.llm.domain.CaptionImageResponse;
import ai.core.llm.domain.Choice;
import ai.core.llm.domain.CompletionRequest;
import ai.core.llm.domain.CompletionResponse;
import ai.core.llm.domain.EmbeddingRequest;
import ai.core.llm.domain.EmbeddingResponse;
import ai.core.llm.domain.FinishReason;
import ai.core.llm.domain.FunctionCall;
import ai.core.llm.domain.RerankingRequest;
import ai.core.llm.domain.RerankingResponse;
import ai.core.llm.domain.Usage;
import ai.core.llm.streaming.StreamingCallback;
import ai.core.tool.ToolCall;
import ai.core.tool.ToolCallParameter;
import ai.core.tool.ToolCallResult;
import ai.core.tool.approval.AgentPauseState;
import ai.core.tool.approval.ApprovalResumeInput;
import ai.core.tool.approval.ApprovedCallReceipt;
import ai.core.tool.approval.ToolApprovalPauseHandler;
import ai.core.tool.approval.ToolApprovalPolicy;
import ai.core.tool.approval.ToolApprovalRule;
import ai.core.tool.tools.SubAgentToolCall;
import org.junit.jupiter.api.Test;

import java.time.ZonedDateTime;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Queue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Verifies non-blocking session tool approval pause/resume, A2A metadata propagation,
 * and subagent fail-closed enforcement without silent bypass.
 *
 * @author Stephen
 */
class SessionToolApprovalTest {
    private static Choice toolCallChoice(FunctionCall... calls) {
        var msg = new AssistantMessage();
        msg.content = "";
        msg.toolCalls = List.of(calls);
        return Choice.of(FinishReason.TOOL_CALLS, msg.toMessage());
    }

    private static Choice textChoice(String text) {
        var msg = new AssistantMessage();
        msg.content = text;
        return Choice.of(FinishReason.STOP, msg.toMessage());
    }

    private static ToolApprovalPolicy requirePolicy(String toolName) {
        return (tool, call, providerId) -> toolName.equals(tool.getName())
                ? Optional.of(new ToolApprovalRule("api:app:svc:" + toolName, null, null, "TERMINATE_TIMEOUT", null))
                : Optional.empty();
    }

    @Test
    void sessionPausesNonBlockinglyEvenWhenAutoApproveAllAndResumesExactlyOnce() throws Exception {
        var executions = new AtomicInteger();
        var capturedArgs = new AtomicReference<String>();
        var tool = new RecordingTool("issue_refund", executions, capturedArgs);
        var provider = new ScriptedLLMProvider(List.of(
                toolCallChoice(FunctionCall.of("call_s1", "function", "issue_refund", "{\"order_id\":\"ORD-9\"}")),
                textChoice("Refund completed for ORD-9")
        ));
        var context = ExecutionContext.builder().sessionId("sess-1").userId("u-1").build();
        context.setToolApprovalPolicy(requirePolicy("issue_refund"));
        var agent = Agent.builder()
                .name("chat-agent")
                .llmProvider(provider)
                .toolCalls(List.of(tool))
                .executionContext(context)
                .build();
        agent.setAuthenticated(true);

        var pausedStateRef = new AtomicReference<AgentPauseState>();
        var tracker = new SessionEventTracker();

        var session = new InProcessAgentSession("sess-1", agent, true, new InMemoryToolPermissionStore());
        try {
            session.setToolApprovalPauseHandler((a, state, snap) -> {
                pausedStateRef.set(state);
                return new ToolApprovalPauseHandler.ApprovalPauseAck(
                        "apr_sess_1", "https://app.example.com/approvals/apr_sess_1", null);
            });
            session.onEvent(tracker);

            session.sendTrackedMessage("refund ORD-9", null, null, "turn-1");
            assertTrue(tracker.pausedLatch.await(5, TimeUnit.SECONDS));

            assertEquals(0, executions.get());
            assertNull(tracker.turnComplete.get());
            assertNotNull(pausedStateRef.get());
            assertEquals("turn-1", pausedStateRef.get().getSessionTurnId());
            assertEquals("USER_INPUT", pausedStateRef.get().getSessionCommandMode());
            assertNotNull(tracker.approvalEvent.get());
            assertEquals("apr_sess_1", tracker.approvalEvent.get().approvalId);
            assertEquals("https://app.example.com/approvals/apr_sess_1", tracker.approvalEvent.get().approvalPageUrl);
            assertFalse(tracker.approvalEvent.get().approvalPageUrl.contains("cap_"));
            assertTrue(tracker.statuses.contains(SessionStatus.WAITING_APPROVAL));

            var pending = pausedStateRef.get().getPendingApproval();
            var receipt = new ApprovedCallReceipt("apr_sess_1", pending.callId(), pending.toolName(), pending.argsSha256());
            var resumeInput = new ApprovalResumeInput(
                    "apr_sess_1", true, null, pausedStateRef.get().getPendingCall(), receipt,
                    pausedStateRef.get().getRemainingCalls(), pausedStateRef.get().getHarnessSnapshot(), null, null);
            assertTrue(session.enqueueApprovalResume(resumeInput, "turn-1"));
            assertTrue(tracker.resumedLatch.await(5, TimeUnit.SECONDS));

            assertEquals(1, executions.get());
            assertEquals("{\"order_id\":\"ORD-9\"}", capturedArgs.get());
            assertNotNull(tracker.turnComplete.get());
            assertEquals("Refund completed for ORD-9", tracker.turnComplete.get().output);
            assertEquals("turn-1", tracker.turnComplete.get().turnId);
            assertEquals(SessionStatus.IDLE, tracker.statuses.getLast());
        } finally {
            session.close();
        }
    }

    @Test
    void sessionRejectFeedsModelWithoutExecutingTool() throws Exception {
        var executions = new AtomicInteger();
        var tool = new RecordingTool("issue_refund", executions, null);
        var provider = new ScriptedLLMProvider(List.of(
                toolCallChoice(FunctionCall.of("call_s2", "function", "issue_refund", "{\"order_id\":\"ORD-2\"}")),
                textChoice("Understood, refund cancelled.")
        ));
        var context = ExecutionContext.builder().sessionId("sess-2").userId("u-1").build();
        context.setToolApprovalPolicy(requirePolicy("issue_refund"));
        var agent = Agent.builder()
                .name("chat-agent")
                .llmProvider(provider)
                .toolCalls(List.of(tool))
                .executionContext(context)
                .build();
        agent.setAuthenticated(true);

        var pausedStateRef = new AtomicReference<AgentPauseState>();
        var pausedLatch = new CountDownLatch(1);
        var resumedLatch = new CountDownLatch(1);
        var turnCompleteRef = new AtomicReference<TurnCompleteEvent>();

        var session = new InProcessAgentSession("sess-2", agent, true, new InMemoryToolPermissionStore());
        try {
            session.setToolApprovalPauseHandler((a, state, snap) -> {
                pausedStateRef.set(state);
                return new ToolApprovalPauseHandler.ApprovalPauseAck("apr_sess_2", "/approvals/apr_sess_2", null);
            });
            session.onEvent(new AgentEventListener() {
                @Override
                public void onStatusChange(StatusChangeEvent event) {
                    if (event.status == SessionStatus.WAITING_APPROVAL) pausedLatch.countDown();
                }

                @Override
                public void onTurnComplete(TurnCompleteEvent event) {
                    turnCompleteRef.set(event);
                    resumedLatch.countDown();
                }
            });

            session.sendTrackedMessage("refund ORD-2", null, null, "turn-2");
            assertTrue(pausedLatch.await(5, TimeUnit.SECONDS));

            var resumeInput = new ApprovalResumeInput(
                    "apr_sess_2", false, "user rejected refund", pausedStateRef.get().getPendingCall(), null,
                    pausedStateRef.get().getRemainingCalls(), pausedStateRef.get().getHarnessSnapshot(), null, null);
            assertTrue(session.enqueueApprovalResume(resumeInput, "turn-2"));
            assertTrue(resumedLatch.await(5, TimeUnit.SECONDS));

            assertEquals(0, executions.get());
            assertNotNull(turnCompleteRef.get());
            assertEquals("Understood, refund cancelled.", turnCompleteRef.get().output);
        } finally {
            session.close();
        }
    }

    @Test
    void a2aEventAdapterIncludesApprovalMetadataOnInputRequired() {
        var state = new A2ATaskState("task-1", "sess-a2a", null);
        var responses = new ArrayList<StreamResponse>();
        var adapter = new A2AEventAdapter("task-1", state, responses::add, null);
        var expires = ZonedDateTime.parse("2026-12-26T10:00:00Z");
        var event = ToolApprovalRequestEvent.of("sess-a2a", "call-a1", "issue_refund", "{\"id\":1}", null)
                .withApprovalMetadata("apr_a1", "https://app.example.com/approvals/apr_a1", "sha_123", expires);

        adapter.onToolApprovalRequest(event);

        assertEquals(TaskState.INPUT_REQUIRED, state.getState());
        assertEquals("apr_a1", state.getAwaitApprovalId());
        assertEquals("https://app.example.com/approvals/apr_a1", state.getAwaitApprovalPageUrl());
        assertEquals("sha_123", state.getAwaitArgsSha256());
        assertEquals(expires.toString(), state.getAwaitExpiresAt());
        assertEquals(1, responses.size());
        var meta = responses.getFirst().statusUpdate.metadata;
        assertEquals("apr_a1", meta.get("approval_id"));
        assertEquals("https://app.example.com/approvals/apr_a1", meta.get("approval_page_url"));
        assertEquals("sha_123", meta.get("args_sha256"));
        assertEquals(expires.toString(), meta.get("wait_expires_at"));
    }

    @Test
    void subagentOwnApprovalPolicyIsNotBypassedAndFailsClosedInline() {
        var executions = new AtomicInteger();
        var childTool = new RecordingTool("delete_prod", executions, null);
        var childProvider = new ScriptedLLMProvider(List.of(
                toolCallChoice(FunctionCall.of("c_sub", "function", "delete_prod", "{\"id\":\"x\"}"))
        ));
        var childCtx = ExecutionContext.builder().sessionId("parent-sess").userId("u-1").build();
        childCtx.setToolApprovalPolicy(requirePolicy("delete_prod"));
        var childAgent = Agent.builder()
                .name("ops-child")
                .llmProvider(childProvider)
                .toolCalls(List.of(childTool))
                .executionContext(childCtx)
                .build();
        childAgent.setAuthenticated(true);

        var subTool = SubAgentToolCall.builder()
                .lazySubAgent("ops-child", "ops helper", () -> childAgent)
                .build();
        var parentCtx = ExecutionContext.builder().sessionId("parent-sess").userId("u-1").build();
        var result = subTool.execute("{\"query\":\"delete x\"}", parentCtx);

        assertEquals(0, executions.get());
        assertTrue(result.isFailed());
        assertTrue(result.getResult().contains("SUBAGENT_APPROVAL_UNSUPPORTED_INLINE"));
        assertEquals(NodeStatus.WAITING_FOR_USER_APPROVAL, childAgent.getNodeStatus());
    }

    @Test
    void serverPermissionLifecycleDoesNotSilentlyBypassSubagent() {
        var gate = new PermissionGate();
        var emitted = new AtomicReference<ToolApprovalRequestEvent>();
        var lifecycle = new ServerPermissionLifecycle("sess-p", event -> {
            if (event instanceof ToolApprovalRequestEvent req) {
                emitted.set(req);
                gate.respond(req.callId, ApprovalDecision.DENY);
            }
        }, gate, false, null, null);
        var subCtx = ExecutionContext.builder().sessionId("subagent:sess-p").parentCallId("parent-call-1").build();
        assertTrue(subCtx.isSubagent());
        var call = FunctionCall.of("call-sub-1", "function", "bash", "{\"command\":\"rm -rf /tmp/x\"}");

        var ex = assertThrows(ToolCallDeniedException.class,
                () -> lifecycle.beforeTool(call, subCtx));
        assertNotNull(ex);
        assertNotNull(emitted.get());
        assertEquals("call-sub-1", emitted.get().callId);
    }

    private static final class SessionEventTracker implements AgentEventListener {
        final AtomicReference<ToolApprovalRequestEvent> approvalEvent = new AtomicReference<>();
        final List<SessionStatus> statuses = new CopyOnWriteArrayList<>();
        final AtomicReference<TurnCompleteEvent> turnComplete = new AtomicReference<>();
        final CountDownLatch pausedLatch = new CountDownLatch(1);
        final CountDownLatch resumedLatch = new CountDownLatch(1);

        @Override
        public void onToolApprovalRequest(ToolApprovalRequestEvent event) {
            approvalEvent.set(event);
        }

        @Override
        public void onStatusChange(StatusChangeEvent event) {
            statuses.add(event.status);
            if (event.status == SessionStatus.WAITING_APPROVAL) pausedLatch.countDown();
        }

        @Override
        public void onTurnComplete(TurnCompleteEvent event) {
            turnComplete.set(event);
            resumedLatch.countDown();
        }
    }

    private static final class RecordingTool extends ToolCall {
        private final AtomicInteger counter;
        private final AtomicReference<String> lastArgs;

        RecordingTool(String name, AtomicInteger counter, AtomicReference<String> lastArgs) {
            super(name, "test tool", List.of(
                    ToolCallParameter.builder().name("order_id").description("order id").classType(String.class).required(Boolean.FALSE).build()
            ));
            this.counter = counter;
            this.lastArgs = lastArgs;
        }

        @Override
        public String getSourceType() {
            return "api";
        }

        @Override
        public String getNamespace() {
            return "billing/RefundService";
        }

        @Override
        public ToolCallResult execute(String arguments) {
            counter.incrementAndGet();
            if (lastArgs != null) lastArgs.set(arguments);
            return ToolCallResult.completed("ok:" + arguments);
        }
    }

    private static final class ScriptedLLMProvider extends LLMProvider {
        private final Queue<Choice> responses;

        ScriptedLLMProvider(List<Choice> responses) {
            super(new LLMProviderConfig("test-model", 0.0, null));
            this.responses = new ArrayDeque<>(responses);
        }

        @Override
        protected CompletionResponse doCompletion(CompletionRequest request) {
            var choice = responses.poll();
            if (choice == null) choice = textChoice("done");
            return CompletionResponse.of(List.of(choice), new Usage(10, 5, 15));
        }

        @Override
        protected CompletionResponse doCompletionStream(CompletionRequest request, StreamingCallback callback) {
            return doCompletion(request);
        }

        @Override
        public EmbeddingResponse embeddings(EmbeddingRequest request) {
            throw new UnsupportedOperationException();
        }

        @Override
        public CaptionImageResponse captionImage(CaptionImageRequest request) {
            throw new UnsupportedOperationException();
        }

        @Override
        public RerankingResponse rerankings(RerankingRequest request) {
            throw new UnsupportedOperationException();
        }

        @Override
        public String name() {
            return "scripted";
        }
    }
}
