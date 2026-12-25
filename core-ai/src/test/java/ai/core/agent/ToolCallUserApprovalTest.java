package ai.core.agent;

import ai.core.agent.guard.CompletionGuard;
import ai.core.agent.guard.GuardVerdict;
import ai.core.agent.lifecycle.AbstractLifecycle;
import ai.core.event.EventCatalog;
import ai.core.event.EventEnvelope;
import ai.core.event.EventSubscription;
import ai.core.event.EventTriggerPrompt;
import ai.core.event.EventTypes;
import ai.core.event.SubscriberKind;
import ai.core.event.SubscriptionMode;
import ai.core.event.SubscriptionState;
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
import ai.core.llm.domain.RoleType;
import ai.core.llm.domain.Usage;
import ai.core.llm.streaming.StreamingCallback;
import ai.core.tool.ToolCall;
import ai.core.tool.ToolCallParameter;
import ai.core.tool.ToolCallResult;
import ai.core.tool.approval.AgentHarnessSnapshot;
import ai.core.tool.approval.AgentPauseState;
import ai.core.tool.approval.ApprovalResumeInput;
import ai.core.tool.approval.ApprovedCallReceipt;
import ai.core.tool.approval.CanonicalToolArguments;
import ai.core.tool.approval.ToolApprovalPolicy;
import ai.core.tool.approval.ToolApprovalRule;
import ai.core.tool.tools.SubAgentToolCall;
import ai.core.utils.JsonUtil;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Queue;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * @author Stephen
 */
class ToolCallUserApprovalTest {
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

    @Test
    void autoApprovedToolExecutesWithoutPausing() {
        var calls = new AtomicInteger();
        var tool = new RecordingTool("refund", calls, null);
        var provider = new ScriptedLLMProvider(List.of(
                toolCallChoice(FunctionCall.of("c1", "function", "refund", "{\"order_id\":\"ORD-1\"}")),
                textChoice("Refund done")
        ));
        var agent = Agent.builder()
                .name("billing")
                .llmProvider(provider)
                .toolCalls(List.of(tool))
                .build();
        agent.setAuthenticated(true);

        var output = agent.run("refund ORD-1", ExecutionContext.empty());

        assertEquals(NodeStatus.COMPLETED, agent.getNodeStatus());
        assertEquals("Refund done", output);
        assertEquals(1, calls.get());
    }

    @Test
    void approvalToolPausesWithoutSideEffectsOrForgedToolMessageAndResumesOnce() {
        var calls = new AtomicInteger();
        var receivedArgs = new ArrayList<String>();
        var tool = new RecordingTool("issue_refund", calls, receivedArgs);
        tool.injectProjectId = true;
        var provider = new ScriptedLLMProvider(List.of(
                toolCallChoice(FunctionCall.of("call_1", "function", "issue_refund", "{\"amount\":199.0,\"order_id\":\"ORD-991\"}")),
                textChoice("Refund ORD-991 succeeded")
        ));
        ToolApprovalPolicy policy = (t, call, pid) -> "issue_refund".equals(t.getName())
                ? Optional.of(new ToolApprovalRule("api-op:billing:refund:issue", null, 86400, "TERMINATE_TIMEOUT", null))
                : Optional.empty();
        var lifecycle = new CountingLifecycle();
        var ctx = ExecutionContext.builder().customVariables(Map.of("project_id", "proj_original")).build();
        ctx.setToolApprovalPolicy(policy);
        var agent = Agent.builder().name("billing").llmProvider(provider).toolCalls(List.of(tool)).build();
        agent.setAuthenticated(true);
        agent.addLifecycle(lifecycle);

        agent.run("please refund ORD-991", ctx);

        assertEquals(NodeStatus.WAITING_FOR_USER_APPROVAL, agent.getNodeStatus());
        assertEquals(0, calls.get());
        assertEquals(0, lifecycle.afterToolCalls.get());
        assertEquals(0, lifecycle.afterRunCalls.get());
        assertEquals(1, lifecycle.afterPausedCalls.get());
        assertTrue(ctx.hasPendingApproval());
        assertEquals(RoleType.ASSISTANT, agent.getMessages().getLast().role);
        assertFalse(agent.getMessages().stream().anyMatch(m -> m.role == RoleType.TOOL));

        var pauseState = ctx.getPauseState();
        var pending = pauseState.getPendingApproval();
        assertTrue(pending.canonicalArgsJson().contains("\"project_id\":\"proj_original\""));
        assertEquals(pending.argsSha256(), CanonicalToolArguments.canonicalizeJson(pending.canonicalArgsJson()).sha256Hex());

        var output = resumeWithSerializedCheckpoint(agent, tool, provider, policy, lifecycle, pauseState);
        assertEquals("Refund ORD-991 succeeded", output);
        assertEquals(1, calls.get());
        assertEquals(1, lifecycle.afterToolCalls.get());
        assertEquals(1, lifecycle.afterRunCalls.get());
        assertTrue(receivedArgs.getFirst().contains("\"project_id\":\"proj_original\""));
        assertFalse(receivedArgs.getFirst().contains("proj_mutated_later"));
    }

    private String resumeWithSerializedCheckpoint(Agent agent, ToolCall tool, LLMProvider provider, ToolApprovalPolicy policy,
                                                  AbstractLifecycle lifecycle, AgentPauseState pauseState) {
        var persistence = new AgentPersistence();
        var serialized = persistence.serialization(agent);
        var harnessJson = JsonUtil.toJson(pauseState.getHarnessSnapshot());
        var pending = pauseState.getPendingApproval();
        var resumedCtx = ExecutionContext.builder().customVariables(Map.of("project_id", "proj_mutated_later")).build();
        resumedCtx.setToolApprovalPolicy(policy);
        var resumedAgent = Agent.builder().name("billing").llmProvider(provider).toolCalls(List.of(tool)).build();
        resumedAgent.setAuthenticated(true);
        resumedAgent.setExecutionContext(resumedCtx);
        resumedAgent.addLifecycle(lifecycle);
        persistence.deserialization(resumedAgent, serialized);
        var resumedSnapshot = JsonUtil.fromJson(AgentHarnessSnapshot.class, harnessJson);
        var frozenCall = FunctionCall.of(pending.callId(), "function", pending.toolName(), pending.canonicalArgsJson());
        var receipt = new ApprovedCallReceipt("apr_1", pending.callId(), pending.toolName(), pending.argsSha256());
        var output = resumedAgent.resumeFromApproval(new ApprovalResumeInput(
                "apr_1", true, null, frozenCall, receipt, pauseState.getRemainingCalls(), resumedSnapshot, null, null));
        assertEquals(NodeStatus.COMPLETED, resumedAgent.getNodeStatus());
        return output;
    }

    @Test
    void rejectedToolFeedsDeniedMessageToModelWithoutExecutingTool() {
        var calls = new AtomicInteger();
        var tool = new RecordingTool("delete_db", calls, null);
        var provider = new ScriptedLLMProvider(List.of(
                toolCallChoice(FunctionCall.of("c1", "function", "delete_db", "{\"order_id\":\"db1\"}")),
                textChoice("Understood, I will not delete the database.")
        ));
        ToolApprovalPolicy policy = (t, call, pid) -> Optional.of(new ToolApprovalRule("ref1", null, 86400, "TERMINATE_TIMEOUT", null));

        var ctx = ExecutionContext.empty();
        ctx.setToolApprovalPolicy(policy);
        var agent = Agent.builder().name("ops").llmProvider(provider).toolCalls(List.of(tool)).build();
        agent.setAuthenticated(true);

        agent.run("delete db1", ctx);
        assertEquals(NodeStatus.WAITING_FOR_USER_APPROVAL, agent.getNodeStatus());
        assertEquals(0, calls.get());

        var pauseState = ctx.getPauseState();
        var pending = pauseState.getPendingApproval();
        var frozenCall = FunctionCall.of(pending.callId(), "function", pending.toolName(), pending.canonicalArgsJson());
        var output = agent.resumeFromApproval(new ApprovalResumeInput(
                "apr_reject", false, "too risky", frozenCall, null, List.of(), pauseState.getHarnessSnapshot(), null, null));

        assertEquals(NodeStatus.COMPLETED, agent.getNodeStatus());
        assertEquals("Understood, I will not delete the database.", output);
        assertEquals(0, calls.get());
        assertTrue(agent.getMessages().stream()
                .anyMatch(m -> m.role == RoleType.TOOL && m.getJoinedTextContent().contains("[USER_APPROVAL_DENIED]")));
    }

    @Test
    void multiToolTurnExecutesPrefixAndPausesSeriallyForEachApprovalTool() {
        var autoCalls = new AtomicInteger();
        var approveCalls1 = new AtomicInteger();
        var approveCalls2 = new AtomicInteger();
        var autoTool = new RecordingTool("read_order", autoCalls, null);
        var approveTool1 = new RecordingTool("charge_card", approveCalls1, null);
        var approveTool2 = new RecordingTool("send_receipt", approveCalls2, null);

        var provider = new ScriptedLLMProvider(List.of(
                toolCallChoice(
                        FunctionCall.of("c1", "function", "read_order", "{\"order_id\":\"1\"}"),
                        FunctionCall.of("c2", "function", "charge_card", "{\"order_id\":\"1\"}"),
                        FunctionCall.of("c3", "function", "send_receipt", "{\"order_id\":\"1\"}")
                ),
                textChoice("All 3 steps complete")
        ));
        ToolApprovalPolicy policy = (t, call, pid) -> "charge_card".equals(t.getName()) || "send_receipt".equals(t.getName())
                ? Optional.of(new ToolApprovalRule("ref", null, 86400, "TERMINATE_TIMEOUT", null))
                : Optional.empty();

        var ctx = ExecutionContext.empty();
        ctx.setToolApprovalPolicy(policy);
        var agent = Agent.builder()
                .name("checkout")
                .llmProvider(provider)
                .toolCalls(List.of(autoTool, approveTool1, approveTool2))
                .build();
        agent.setAuthenticated(true);

        agent.run("checkout order 1", ctx);
        assertEquals(NodeStatus.WAITING_FOR_USER_APPROVAL, agent.getNodeStatus());
        assertEquals(1, autoCalls.get());
        assertEquals(0, approveCalls1.get());
        assertEquals(0, approveCalls2.get());
        assertEquals("c2", ctx.getPauseState().getPendingApproval().callId());
        assertEquals(1, ctx.getPauseState().getRemainingCalls().size());
        assertEquals("c3", ctx.getPauseState().getRemainingCalls().getFirst().id);

        var p1 = ctx.getPauseState();
        var call2 = FunctionCall.of("c2", "function", "charge_card", p1.getPendingApproval().canonicalArgsJson());
        agent.resumeFromApproval(new ApprovalResumeInput(
                "apr_2", true, null, call2,
                new ApprovedCallReceipt("apr_2", "c2", "charge_card", p1.getPendingApproval().argsSha256()),
                p1.getRemainingCalls(), p1.getHarnessSnapshot(), null, null));

        assertEquals(NodeStatus.WAITING_FOR_USER_APPROVAL, agent.getNodeStatus());
        assertEquals(1, approveCalls1.get());
        assertEquals(0, approveCalls2.get());
        assertEquals("c3", ctx.getPauseState().getPendingApproval().callId());

        var p2 = ctx.getPauseState();
        var call3 = FunctionCall.of("c3", "function", "send_receipt", p2.getPendingApproval().canonicalArgsJson());
        var finalOut = agent.resumeFromApproval(new ApprovalResumeInput(
                "apr_3", true, null, call3,
                new ApprovedCallReceipt("apr_3", "c3", "send_receipt", p2.getPendingApproval().argsSha256()),
                p2.getRemainingCalls(), p2.getHarnessSnapshot(), null, null));

        assertEquals(NodeStatus.COMPLETED, agent.getNodeStatus());
        assertEquals("All 3 steps complete", finalOut);
        assertEquals(1, approveCalls2.get());
    }

    @Test
    void harnessEvidenceAndOriginalQuerySurvivePauseAndResume() {
        var evidenceCalls = new AtomicInteger();
        var approvalCalls = new AtomicInteger();
        var evidenceTool = new RecordingTool("fetch_evidence", evidenceCalls, null);
        var approveTool = new RecordingTool("commit_change", approvalCalls, null);
        var capturedTaskInputs = new ArrayList<String>();
        var capturedEvidenceCounts = new ArrayList<Integer>();

        CompletionGuard guard = ctx -> {
            capturedTaskInputs.add(ctx.taskInput());
            capturedEvidenceCounts.add(ctx.runToolResults().size());
            return GuardVerdict.satisfied();
        };

        var provider = new ScriptedLLMProvider(List.of(
                toolCallChoice(
                        FunctionCall.of("e1", "function", "fetch_evidence", "{\"order_id\":\"9\"}"),
                        FunctionCall.of("a1", "function", "commit_change", "{\"order_id\":\"9\"}")
                ),
                textChoice("Committed safely")
        ));
        ToolApprovalPolicy policy = (t, call, pid) -> "commit_change".equals(t.getName())
                ? Optional.of(new ToolApprovalRule("ref", null, 86400, "TERMINATE_TIMEOUT", null))
                : Optional.empty();

        var ctx = ExecutionContext.empty();
        ctx.setToolApprovalPolicy(policy);
        var agent = Agent.builder()
                .name("guarded")
                .llmProvider(provider)
                .toolCalls(List.of(evidenceTool, approveTool))
                .completionGuard(guard)
                .build();
        agent.setAuthenticated(true);

        agent.run("original query 9", ctx);
        assertEquals(NodeStatus.WAITING_FOR_USER_APPROVAL, agent.getNodeStatus());
        assertEquals(1, ctx.getPauseState().getHarnessSnapshot().evidenceRecords().size());
        assertEquals("original query 9", ctx.getPauseState().getHarnessSnapshot().originalQuery());

        var pauseState = ctx.getPauseState();
        var call = FunctionCall.of("a1", "function", "commit_change", pauseState.getPendingApproval().canonicalArgsJson());
        var out = agent.resumeFromApproval(new ApprovalResumeInput(
                "apr_h1", true, null, call,
                new ApprovedCallReceipt("apr_h1", "a1", "commit_change", pauseState.getPendingApproval().argsSha256()),
                pauseState.getRemainingCalls(), pauseState.getHarnessSnapshot(), null, null));

        assertEquals(NodeStatus.COMPLETED, agent.getNodeStatus());
        assertEquals("Committed safely", out);
        assertEquals(List.of("original query 9"), capturedTaskInputs);
        assertEquals(List.of(2), capturedEvidenceCounts);
    }

    @Test
    void inlineSubagentApprovalToolFailsClosedWithoutCallingExternalEndpoint() {
        var externalCalls = new AtomicInteger();
        var protectedTool = new RecordingTool("wire_transfer", externalCalls, null);
        var childProvider = new ScriptedLLMProvider(List.of(
                toolCallChoice(FunctionCall.of("sub_c1", "function", "wire_transfer", "{\"order_id\":\"w1\"}"))
        ));
        ToolApprovalPolicy policy = (t, call, pid) -> Optional.of(new ToolApprovalRule("ref", null, 86400, "TERMINATE_TIMEOUT", null));

        var subAgent = Agent.builder()
                .name("child")
                .llmProvider(childProvider)
                .toolCalls(List.of(protectedTool))
                .build();
        subAgent.setAuthenticated(true);

        var subTool = SubAgentToolCall.builder()
                .name("delegate_child")
                .description("child agent")
                .subAgent(subAgent)
                .build();

        var parentCtx = ExecutionContext.empty();
        parentCtx.setToolApprovalPolicy(policy);
        var result = subTool.execute("{\"query\":\"transfer now\"}", parentCtx);

        assertTrue(result.isFailed());
        assertTrue(result.getResult().contains("SUBAGENT_APPROVAL_UNSUPPORTED_INLINE"));
        assertEquals(0, externalCalls.get());
    }

    @Test
    void validationRunsBeforeApprovalGateAndTamperedDigestFailsClosed() {
        var calls = new AtomicInteger();
        var tool = new RecordingTool("issue_refund", calls, null);
        var provider = new ScriptedLLMProvider(List.of(
                toolCallChoice(FunctionCall.of("c_bad", "function", "issue_refund", "{}")),
                toolCallChoice(FunctionCall.of("c_ok", "function", "issue_refund", "{\"order_id\":\"ORD-2\"}")),
                textChoice("Done after validation")
        ));
        ToolApprovalPolicy policy = (t, call, pid) -> Optional.of(new ToolApprovalRule("ref", null, 86400, "TERMINATE_TIMEOUT", null));

        var ctx = ExecutionContext.empty();
        ctx.setToolApprovalPolicy(policy);
        var agent = Agent.builder().name("billing").llmProvider(provider).toolCalls(List.of(tool)).build();
        agent.setAuthenticated(true);

        agent.run("refund", ctx);
        assertEquals(NodeStatus.WAITING_FOR_USER_APPROVAL, agent.getNodeStatus());
        assertEquals("c_ok", ctx.getPauseState().getPendingApproval().callId());
        assertEquals(0, calls.get());

        var pauseState = ctx.getPauseState();
        var pending = pauseState.getPendingApproval();
        var tamperedCall = FunctionCall.of(pending.callId(), "function", pending.toolName(), "{\"order_id\":\"TAMPERED\"}");
        var receipt = new ApprovedCallReceipt("apr_tamper", pending.callId(), pending.toolName(), pending.argsSha256());
        var out = agent.resumeFromApproval(new ApprovalResumeInput(
                "apr_tamper", true, null, tamperedCall, receipt, List.of(), pauseState.getHarnessSnapshot(), null, null));

        assertEquals(NodeStatus.COMPLETED, agent.getNodeStatus());
        assertEquals("Done after validation", out);
        assertEquals(0, calls.get());
        assertTrue(agent.getMessages().stream()
                .anyMatch(m -> m.role == RoleType.TOOL && m.getJoinedTextContent().contains("APPROVAL_ARGS_DIGEST_MISMATCH")));
    }

    @Test
    void evalModeBlocksApprovalToolWithoutPausing() {
        var calls = new AtomicInteger();
        var tool = new RecordingTool("charge", calls, null);
        var provider = new ScriptedLLMProvider(List.of(
                toolCallChoice(FunctionCall.of("c_eval", "function", "charge", "{\"order_id\":\"E-1\"}")),
                textChoice("Eval handled block")
        ));
        ToolApprovalPolicy policy = (t, call, pid) -> Optional.of(new ToolApprovalRule("ref", null, 86400, "TERMINATE_TIMEOUT", null));

        var ctx = ExecutionContext.builder()
                .customVariables(Map.of("__eval_mode", Boolean.TRUE))
                .build();
        ctx.setToolApprovalPolicy(policy);
        var agent = Agent.builder().name("eval_agent").llmProvider(provider).toolCalls(List.of(tool)).build();
        agent.setAuthenticated(true);

        var out = agent.run("eval charge", ctx);
        assertEquals(NodeStatus.COMPLETED, agent.getNodeStatus());
        assertEquals("Eval handled block", out);
        assertEquals(0, calls.get());
        assertFalse(ctx.hasPendingApproval());
        assertTrue(agent.getMessages().stream()
                .anyMatch(m -> m.role == RoleType.TOOL && m.getJoinedTextContent().contains("EVAL_MODE_APPROVAL_BLOCKED")));
    }

    @Test
    void eventTriggerPromptStripsSensitiveTokenFieldsButKeepsApprovalPageUrl() {
        var now = Instant.parse("2026-12-25T08:00:00Z");
        var envelope = new EventEnvelope(
                "evt_1", EventTypes.AGENT_RUN_WAITING_FOR_INPUT, EventTypes.SUBJECT_AGENT_RUN, "run_1",
                2L, "dedupe_1", 1, now,
                Map.of(
                        "waitingKind", "tool_approval",
                        "approvalId", "apr_1",
                        "approvalPageUrl", "https://app.example.com/approvals/apr_1",
                        "token", "cap_secret_should_never_appear",
                        "auth_url", "https://app.example.com/approvals/apr_1#t=cap_secret_2"
                ),
                Map.of(), 0, "corr_1"
        );
        var sub = new EventSubscription(
                "sub_1", SubscriberKind.SESSION, "sess_1", "user_1",
                EventTypes.SUBJECT_AGENT_RUN, "run_1",
                List.of(EventTypes.AGENT_RUN_WAITING_FOR_INPUT), Map.of(),
                SubscriptionMode.ONCE, "notify user", "task", false,
                SubscriptionState.MATCHED, 1, "corr_1",
                0L, 2L, null, null, "evt_1", now, now, now.plusSeconds(3600), now);
        var rendered = EventTriggerPrompt.render("del_1", sub, envelope, EventCatalog.defaultCatalog(), 4);

        assertTrue(rendered.contains("https://app.example.com/approvals/apr_1"));
        assertFalse(rendered.contains("cap_secret_should_never_appear"));
        assertFalse(rendered.contains("cap_secret_2"));
    }

    private static final class CountingLifecycle extends AbstractLifecycle {
        final AtomicInteger afterToolCalls = new AtomicInteger();
        final AtomicInteger afterRunCalls = new AtomicInteger();
        final AtomicInteger afterPausedCalls = new AtomicInteger();

        @Override
        public void afterTool(FunctionCall functionCall, ExecutionContext executionContext, ToolCallResult toolResult) {
            afterToolCalls.incrementAndGet();
        }

        @Override
        public void afterAgentRun(String query, AtomicReference<String> result, ExecutionContext executionContext) {
            afterRunCalls.incrementAndGet();
        }

        @Override
        public void afterAgentPaused(Node<?> node, ExecutionContext executionContext) {
            afterPausedCalls.incrementAndGet();
        }
    }

    private static final class RecordingTool extends ToolCall {
        private final AtomicInteger counter;
        private final List<String> receivedArgs;
        boolean injectProjectId;

        RecordingTool(String name, AtomicInteger counter, List<String> receivedArgs) {
            super(name, "recording tool", List.of(
                    ToolCallParameter.builder().name("order_id").description("order id").classType(String.class).required(Boolean.TRUE).build()
            ));
            this.counter = counter;
            this.receivedArgs = receivedArgs;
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
        public boolean applyContextArguments(Map<String, Object> args, ExecutionContext context) {
            if (injectProjectId && context != null) {
                var projectId = context.getCustomVariable("project_id", String.class);
                if (projectId != null) {
                    args.put("project_id", projectId);
                    return true;
                }
            }
            return false;
        }

        @Override
        public ToolCallResult execute(String arguments) {
            counter.incrementAndGet();
            if (receivedArgs != null) receivedArgs.add(arguments);
            return ToolCallResult.completed("ok:" + arguments);
        }
    }

    private static final class ScriptedLLMProvider extends LLMProvider {
        private final Queue<Choice> choices;

        ScriptedLLMProvider(List<Choice> choices) {
            super(new LLMProviderConfig("test-model", 0.0, null));
            this.choices = new ArrayDeque<>(choices);
        }

        @Override
        protected CompletionResponse doCompletion(CompletionRequest request) {
            var choice = choices.poll();
            if (choice == null) choice = textChoice("done");
            return CompletionResponse.of(List.of(choice), new Usage(10, 5, 15));
        }

        @Override
        protected CompletionResponse doCompletionStream(CompletionRequest request, StreamingCallback callback) {
            return doCompletion(request);
        }

        @Override
        public EmbeddingResponse embeddings(EmbeddingRequest request) {
            return null;
        }

        @Override
        public RerankingResponse rerankings(RerankingRequest request) {
            return null;
        }

        @Override
        public CaptionImageResponse captionImage(CaptionImageRequest request) {
            return null;
        }

        @Override
        public String name() {
            return "scripted";
        }
    }
}
