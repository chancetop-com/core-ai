package ai.core.session;

import ai.core.agent.Agent;
import ai.core.agent.CancellationToken;
import ai.core.agent.ExecutionContext;
import ai.core.agent.subagent.SubagentModelRef;
import ai.core.agent.subagent.SubagentThreadKind;
import ai.core.api.server.session.AgentEvent;
import ai.core.api.server.session.ApprovalDecision;
import ai.core.api.server.session.ToolApprovalRequestEvent;
import ai.core.api.server.session.ToolApprovalResolvedEvent;
import ai.core.api.server.session.ToolResultEvent;
import ai.core.api.server.session.ToolStartEvent;
import ai.core.llm.domain.FunctionCall;
import ai.core.tool.ToolCall;
import ai.core.tool.ToolCallResult;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The forwarded tool_start event carries the tool's origin (sourceType) as toolType — clients group
 * tool calls by it (the desktop lists subagent / mcp / api / agent calls under their own chip).
 *
 * @author stephen
 */
class ServerPermissionLifecycleTest {
    @Test
    void toolTypeComesFromTheToolsTheModelAlreadyHas() {
        var tool = Mockito.mock(ToolCall.class);
        Mockito.when(tool.getName()).thenReturn("lookup_order");
        Mockito.when(tool.getSourceType()).thenReturn("mcp");
        var agent = Mockito.mock(Agent.class);
        Mockito.when(agent.getLatestToolCalls()).thenReturn(List.of(tool));

        assertEquals("mcp", ServerPermissionLifecycle.toolTypesOf(agent).apply("lookup_order"));
        assertEquals("builtin", ServerPermissionLifecycle.toolTypesOf(agent).apply("unknown"));
        Mockito.verify(agent, Mockito.never()).getToolCalls();
    }

    @Test
    void startEventCarriesTheToolSourceType() {
        var events = new ArrayList<AgentEvent>();
        var lifecycle = new ServerPermissionLifecycle("s-1", events::add, null, true, null,
                toolName -> "task".equals(toolName) ? "subagent" : "builtin");

        lifecycle.beforeTool(FunctionCall.of("call-1", "function", "task", "{}"), context());

        var event = (ToolStartEvent) events.getFirst();
        assertEquals("subagent", event.toolType);
    }

    @Test
    void startEventLeavesToolTypeUnsetWithoutAResolver() {
        var events = new ArrayList<AgentEvent>();
        var lifecycle = new ServerPermissionLifecycle("s-1", events::add, null, true, null, null);

        lifecycle.beforeTool(FunctionCall.of("call-1", "function", "read_file", "{}"), context());

        var event = (ToolStartEvent) events.getFirst();
        assertNull(event.toolType);
    }

    @Test
    void startEventUsesTheExplicitAndThreadModel() {
        var events = new ArrayList<AgentEvent>();
        var lifecycle = new ServerPermissionLifecycle("s-1", events::add, null, true, null, null);
        var context = context();
        context.getSubagentThreads().registerWithModel("sa-1", SubagentThreadKind.TASK, "general-purpose-agent", "d",
                new SubagentModelRef("m-thread", "p1"), null);

        lifecycle.beforeTool(FunctionCall.of("call-1", "function", "task",
                "{\"subagent_type\":\"general-purpose-agent\",\"task_id\":\"sa-1\",\"model\":\"m-call\"}"), context);
        assertEquals("m-call", ((ToolStartEvent) events.get(0)).model);

        events.clear();
        lifecycle.beforeTool(FunctionCall.of("call-2", "function", "task", "{\"task_id\":\"sa-1\"}"), context);
        assertEquals("m-thread", ((ToolStartEvent) events.get(0)).model);
    }

    @Test
    void subagentCallsNameTheToolCallThatSpawnedThem() {
        var events = new ArrayList<AgentEvent>();
        var lifecycle = new ServerPermissionLifecycle("s-1", events::add, null, true, null, null);
        var subContext = ExecutionContext.builder()
                .sessionId("subagent:explore-1")
                .parentCallId("call-task-1")
                .build();
        var call = FunctionCall.of("call-2", "function", "read_file", "{\"file_path\":\"a.md\"}");

        lifecycle.beforeTool(call, subContext);
        lifecycle.afterTool(call, subContext, ToolCallResult.completed("ok"));

        assertEquals("call-task-1", ((ToolStartEvent) events.get(0)).parentCallId);
        assertEquals("call-task-1", ((ToolResultEvent) events.get(1)).parentCallId);
    }

    @Test
    void topLevelCallsHaveNoParent() {
        var events = new ArrayList<AgentEvent>();
        var lifecycle = new ServerPermissionLifecycle("s-1", events::add, null, true, null, null);
        var call = FunctionCall.of("call-1", "function", "read_file", "{\"file_path\":\"a.md\"}");

        lifecycle.beforeTool(call, context());

        assertNull(((ToolStartEvent) events.getFirst()).parentCallId);
    }

    @Test
    void approvalNamesTheSubagentAndIsResolvedByItsAnswer() throws Exception {
        var approvals = new Approvals();
        var call = approvals.ask("call-1", subagent("sa-1", "lint module A"));

        var request = approvals.awaitRequest(1);
        assertEquals("sa-1", request.taskId);
        assertEquals("lint module A", request.taskName);
        approvals.gate.respond("call-1", ApprovalDecision.APPROVE);

        assertTrue(call.get(5, TimeUnit.SECONDS));
        var resolved = approvals.resolved();
        assertEquals("sa-1", resolved.taskId);
        assertEquals(ApprovalDecision.APPROVE, resolved.decision);
    }

    @Test
    void cancellingTheSubagentResolvesItsRequest() throws Exception {
        var approvals = new Approvals();
        var subagent = subagent("sa-1", "job");
        var call = approvals.ask("call-1", subagent);
        approvals.awaitRequest(1);

        subagent.getCancellationToken().cancel();

        assertFalse(call.get(5, TimeUnit.SECONDS));
        assertEquals(ApprovalDecision.DENY, approvals.resolved().decision);
    }

    @Test
    void denyingOneSubagentLeavesTheOthersAlone() throws Exception {
        var approvals = new Approvals();
        var denied = subagent("sa-1", "job A");
        var other = subagent("sa-2", "job B");
        var deniedCall = approvals.ask("call-1", denied);
        var otherCall = approvals.ask("call-2", other);
        approvals.awaitRequest(2);
        Thread.sleep(200);

        approvals.gate.respond("call-1", ApprovalDecision.DENY);
        assertFalse(deniedCall.get(5, TimeUnit.SECONDS));
        assertFalse(denied.getCancellationToken().isCancelled(), "a refusal concerns the call, not the subagent");
        assertFalse(other.getCancellationToken().isCancelled());

        approvals.gate.respond("call-2", ApprovalDecision.APPROVE);
        assertTrue(otherCall.get(5, TimeUnit.SECONDS));
    }

    @Test
    void sameCallIdFromTwoSubagentsIsAnsweredOnePerRequest() throws Exception {
        var approvals = new Approvals();
        var first = approvals.ask("functions.bash:0", subagent("sa-1", "job A"));
        approvals.awaitRequest(1);
        var second = approvals.ask("functions.bash:0", subagent("sa-2", "job B"));
        Thread.sleep(200);
        assertEquals(1, approvals.requests(), "the second request must wait until the id is free");

        approvals.gate.respond("functions.bash:0", ApprovalDecision.APPROVE);
        assertTrue(first.get(5, TimeUnit.SECONDS));
        assertEquals("sa-2", approvals.awaitRequest(2).taskId);
        assertFalse(second.isDone(), "the first answer must not release the second command");
        approvals.gate.respond("functions.bash:0", ApprovalDecision.DENY);
        assertFalse(second.get(5, TimeUnit.SECONDS));
    }

    @Test
    void deniedCallIsClosedWithAFailedResult() throws Exception {
        var approvals = new Approvals();
        var call = approvals.ask("call-1", subagent("sa-1", "job"));
        approvals.awaitRequest(1);
        approvals.gate.respond("call-1", ApprovalDecision.DENY);
        assertFalse(call.get(5, TimeUnit.SECONDS));

        var result = (ToolResultEvent) approvals.events.getLast();
        assertEquals("call-1", result.callId);
        assertEquals("sa-1", result.taskId);
        assertEquals("failure", result.status);
        assertEquals("denied: run_bash_command", result.result);
    }

    @Test
    void savedDenyRuleSaysWhyTheCallDidNotRun() {
        var store = new FileRuleBasedPermissionStore(null);
        store.deny("run_bash_command");
        var events = new ArrayList<AgentEvent>();
        var lifecycle = new ServerPermissionLifecycle("s-1", events::add, new PermissionGate(), false, store, null);
        var call = FunctionCall.of("call-1", "function", "run_bash_command", "{\"command\":\"ls\"}");

        var denied = assertThrows(ToolCallDeniedException.class, () -> lifecycle.beforeTool(call, context()));
        assertEquals("denied: run_bash_command, a saved permission rule always denies it", denied.getMessage());
        assertEquals(denied.getMessage(), ((ToolResultEvent) events.getLast()).result);
    }

    @Test
    void requestThatCannotBeDeliveredDoesNotBlockTheNextCallWithItsId() {
        var gate = new PermissionGate();
        var requests = new ArrayList<ToolApprovalRequestEvent>();
        var lifecycle = new ServerPermissionLifecycle("s-1", event -> {
            if (!(event instanceof ToolApprovalRequestEvent request)) return;
            requests.add(request);
            if (requests.size() == 1) throw new IllegalStateException("the client went away");
            gate.respond(request.callId, ApprovalDecision.APPROVE);
        }, gate, false, null, null);
        var call = FunctionCall.of("bash:0", "function", "run_bash_command", "{}");

        assertThrows(IllegalStateException.class, () -> lifecycle.beforeTool(call, context()));
        assertTimeoutPreemptively(Duration.ofSeconds(10), () -> lifecycle.beforeTool(call, context()));
        assertEquals(2, requests.size());
    }

    @Test
    void unansweredRequestIsNotAnAnswer() {
        var gate = new PermissionGate();
        assertTrue(gate.prepare("call-1", "approval-1"));
        assertNull(gate.waitForApproval("call-1", 10, null));
        assertFalse(gate.tryRespond("call-1", ApprovalDecision.APPROVE, "approval-1"), "expired callId returns false");
        assertTrue(gate.prepare("call-1", "approval-2"), "an expired request must free its id");
        assertFalse(gate.tryRespond("call-1", ApprovalDecision.APPROVE, "approval-1"),
                "stale approvalId from timed-out request must not approve a newer request reusing callId");
        assertTrue(gate.tryRespond("call-1", ApprovalDecision.APPROVE, "approval-2"));
        assertEquals(ApprovalDecision.APPROVE, gate.waitForApproval("call-1", 1000, null));
    }

    @Test
    void sessionApprovalForWriteAlsoAllowsEditAndNotifiesListener() {
        var gate = new PermissionGate();
        var asked = new ArrayList<String>();
        var granted = new ArrayList<String>();
        var lifecycle = new ServerPermissionLifecycle("s-1", event -> {
            if (event instanceof ToolApprovalRequestEvent request) {
                asked.add(request.toolName);
                gate.respond(request.callId, ApprovalDecision.APPROVE_SESSION);
            }
        }, gate, false, new FileRuleBasedPermissionStore(null), null);
        lifecycle.onSessionAllow(granted::add);

        lifecycle.beforeTool(FunctionCall.of("c1", "function", "write_file", "{\"file_path\":\"a.py\"}"), context());
        lifecycle.beforeTool(FunctionCall.of("c2", "function", "edit_file", "{\"file_path\":\"a.py\"}"), context());

        assertEquals(List.of("write_file"), asked);
        assertTrue(granted.contains("write_file"));
        assertTrue(granted.contains("edit_file"));
    }

    @Test
    void explicitDenyRuleWinsOverSessionApproval() {
        var store = new FileRuleBasedPermissionStore(null);
        store.deny("edit_file(secret.txt)");
        var lifecycle = new ServerPermissionLifecycle("s-1", event -> {
        }, new PermissionGate(), false, store, null);
        lifecycle.allowToolsForSession(List.of("write_file", "edit_file"));

        var call = FunctionCall.of("c1", "function", "edit_file", "{\"file_path\":\"secret.txt\"}");
        var denied = assertThrows(ToolCallDeniedException.class, () -> lifecycle.beforeTool(call, context()));
        assertEquals(ToolCallDeniedException.Reason.SAVED_RULE, denied.reason());
    }

    @Test
    void cancellingMainTurnWhileWaitingForApprovalThrowsCancelledReason() throws Exception {
        var gate = new PermissionGate();
        var requested = new CompletableFuture<String>();
        var lifecycle = new ServerPermissionLifecycle("s-1", event -> {
            if (event instanceof ToolApprovalRequestEvent request) requested.complete(request.callId);
        }, gate, false, null, null);
        var token = CancellationToken.create();
        var ctx = ExecutionContext.builder().sessionId("s-1").cancellationToken(token).build();
        var call = FunctionCall.of("c1", "function", "run_bash_command", "{\"command\":\"rm -rf tmp\"}");

        var future = CompletableFuture.supplyAsync(() -> {
            try {
                lifecycle.beforeTool(call, ctx);
                return null;
            } catch (ToolCallDeniedException e) {
                return e.reason();
            }
        }, Executors.newVirtualThreadPerTaskExecutor());

        assertEquals("c1", requested.get(5, TimeUnit.SECONDS));
        token.cancel();
        assertEquals(ToolCallDeniedException.Reason.CANCELLED, future.get(5, TimeUnit.SECONDS));
    }

    @Test
    void refusingAnotherAgentsCallLeavesTheTurnRunning() throws InterruptedException {
        var gate = new PermissionGate();
        var events = new CopyOnWriteArrayList<AgentEvent>();
        var lifecycle = new ServerPermissionLifecycle("s-1", event -> {
            events.add(event);
            if (event instanceof ToolApprovalRequestEvent request) {
                // answered while the call is parked, as a person would
                CompletableFuture.delayedExecutor(100, TimeUnit.MILLISECONDS)
                        .execute(() -> gate.respond(request.callId, ApprovalDecision.DENY));
            }
        }, gate, true, null, null);
        var context = subagent("task-1", "reviewer");
        var call = FunctionCall.of("call-1", "function", "run_bash_command", "{\"command\":\"ls\"}");

        assertTrue(lifecycle.permitted(call, context, true), "full access answers for the user");
        assertTrue(events.isEmpty());
        assertEquals(ApprovalDecision.DENY, lifecycle.ask(call, context));
        assertFalse(context.getCancellationToken().isCancelled());
        assertEquals("reviewer", ((ToolApprovalRequestEvent) events.getFirst()).taskName);
        assertEquals(ApprovalDecision.DENY, ((ToolApprovalResolvedEvent) events.getLast()).decision);
        assertEquals(2, events.size(), "the other agent reports how its call ended");
    }

    private ExecutionContext subagent(String taskId, String taskName) {
        return ExecutionContext.builder().sessionId("subagent:" + taskId).taskId(taskId).taskName(taskName)
                .cancellationToken(CancellationToken.create()).build();
    }

    private ExecutionContext context() {
        return ExecutionContext.builder().sessionId("s-1").build();
    }

    private static final class Approvals {
        final PermissionGate gate = new PermissionGate();
        final List<AgentEvent> events = new CopyOnWriteArrayList<>();
        final ServerPermissionLifecycle lifecycle = new ServerPermissionLifecycle("s-1", events::add, gate, false, null, null);

        CompletableFuture<Boolean> ask(String callId, ExecutionContext context) {
            return CompletableFuture.supplyAsync(() -> {
                try {
                    lifecycle.beforeTool(FunctionCall.of(callId, "function", "run_bash_command", "{\"command\":\"ls\"}"), context);
                    return Boolean.TRUE;
                } catch (ToolCallDeniedException e) {
                    return Boolean.FALSE;
                }
            }, Executors.newVirtualThreadPerTaskExecutor());
        }

        long requests() {
            return events.stream().filter(ToolApprovalRequestEvent.class::isInstance).count();
        }

        ToolApprovalRequestEvent awaitRequest(int count) throws InterruptedException {
            for (int i = 0; i < 250 && requests() < count; i++) Thread.sleep(20);
            return (ToolApprovalRequestEvent) events.stream().filter(ToolApprovalRequestEvent.class::isInstance).skip(count - 1).findFirst().orElseThrow();
        }

        ToolApprovalResolvedEvent resolved() {
            return (ToolApprovalResolvedEvent) events.stream().filter(ToolApprovalResolvedEvent.class::isInstance).findFirst().orElseThrow();
        }
    }
}
