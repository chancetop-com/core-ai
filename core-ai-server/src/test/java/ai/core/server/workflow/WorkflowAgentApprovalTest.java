package ai.core.server.workflow;

import ai.core.server.domain.AgentRun;
import ai.core.server.domain.NodeRunStatus;
import ai.core.server.domain.RunStatus;
import ai.core.server.domain.WorkflowNodeRun;
import ai.core.server.domain.WorkflowRun;
import ai.core.server.notification.NotificationService;
import ai.core.server.run.AgentRunStore;
import ai.core.server.sandbox.SandboxService;
import ai.core.server.workflow.executor.AgentExecutor;
import ai.core.server.workflow.executor.RetryingNodeExecutor;
import ai.core.workflow.engine.WorkflowGraph;
import ai.core.workflow.engine.WorkflowNode;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.ZonedDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Verifies Workflow AGENT node suspension on WAITING_APPROVAL, wakeParentFromAgentRun,
 * and cascade cancel of waiting AGENT child runs.
 *
 * @author Stephen
 */
class WorkflowAgentApprovalTest {
    @Test
    void storeAgentRunGatewayReturnsWaitingApprovalImmediatelyAndRecognizesRejected() {
        var runStore = mock(AgentRunStore.class);
        var waitingChild = new AgentRun();
        waitingChild.id = "child-1";
        waitingChild.status = RunStatus.WAITING_APPROVAL;
        waitingChild.traceId = "trace-1";
        when(runStore.get("child-1")).thenReturn(Optional.of(waitingChild));

        var rejectedChild = new AgentRun();
        rejectedChild.id = "child-2";
        rejectedChild.status = RunStatus.REJECTED;
        rejectedChild.error = "run_queue";
        when(runStore.get("child-2")).thenReturn(Optional.of(rejectedChild));

        var gateway = new StoreAgentRunGateway(mock(WorkflowPrivateAgentSafetyValidator.class));
        gateway.agentRunStore = runStore;

        var waitingResult = gateway.awaitResult("child-1");
        assertTrue(waitingResult.waitingApproval());
        assertFalse(waitingResult.completed());
        assertEquals(RunStatus.WAITING_APPROVAL, waitingResult.status());

        var rejectedResult = gateway.awaitResult("child-2");
        assertFalse(rejectedResult.waitingApproval());
        assertFalse(rejectedResult.completed());
        assertEquals(RunStatus.REJECTED, rejectedResult.status());
    }

    @Test
    void agentExecutorReturnsSuspendedAndRetryingExecutorDoesNotRetry() {
        var gateway = mock(AgentRunGateway.class);
        when(gateway.startChildRun(any(), any(), any(), any()))
                .thenReturn(new StartedAgentRun("child-wait-1", "gpt-4.1", null));
        when(gateway.awaitResult("child-wait-1"))
                .thenReturn(AgentRunResult.waitingApproval("trace-1", null));

        var run = new WorkflowRun();
        run.id = "wf-run-1";
        run.workflowId = "wf-1";
        run.input = "{}";
        var node = new WorkflowNode("step-agent", "AGENT", List.of(), Map.of("agent_id", "agt-1"));
        var ctx = new NodeContext(new WorkflowGraph(List.of(), List.of()), run, node, List.of(), new VariablePool(Map.of(), "{}"));

        var outcome = new RetryingNodeExecutor(new AgentExecutor(gateway)).execute(ctx);
        var suspended = assertInstanceOf(NodeOutcome.Suspended.class, outcome);
        assertEquals("child-wait-1", suspended.childRunId());
        verify(gateway).startChildRun(any(), any(), any(), any());
    }

    @Test
    void workflowRunnerWakesParentFromCompletedChildAgentRun() {
        var runStore = mock(WorkflowRunStore.class);
        var nodeRunStore = mock(WorkflowNodeRunStore.class);
        var waitingNode = new WorkflowNodeRun();
        waitingNode.runId = "wf-parent-1";
        waitingNode.nodeId = "agent-node-1";
        waitingNode.nodeType = "AGENT";
        waitingNode.childRunId = "child-run-1";
        waitingNode.status = NodeRunStatus.WAITING;
        when(nodeRunStore.findWaitingByChildRunId("child-run-1")).thenReturn(Optional.of(waitingNode));
        when(nodeRunStore.settleWaitingChild(eq("wf-parent-1"), eq("agent-node-1"), any())).thenReturn(Boolean.TRUE);

        var runner = new WorkflowRunner();
        runner.runStore = runStore;
        runner.nodeRunStore = nodeRunStore;

        var completedChild = new AgentRun();
        completedChild.id = "child-run-1";
        completedChild.status = RunStatus.COMPLETED;
        completedChild.output = "approved result";

        assertTrue(runner.wakeParentFromAgentRun(completedChild));
        var settlementCaptor = ArgumentCaptor.forClass(WorkflowNodeRunStore.ChildSettlement.class);
        verify(nodeRunStore).settleWaitingChild(eq("wf-parent-1"), eq("agent-node-1"), settlementCaptor.capture());
        assertEquals(NodeRunStatus.COMPLETED, settlementCaptor.getValue().status());
        assertEquals("approved result", settlementCaptor.getValue().output());
        verify(runStore).wakePaused(eq("wf-parent-1"), any(ZonedDateTime.class));
    }

    @Test
    void workflowCancellationCascadesToWaitingAgentChildRun() {
        var runStore = mock(WorkflowRunStore.class);
        var nodeRunStore = mock(WorkflowNodeRunStore.class);
        var graphLoader = mock(WorkflowGraphLoader.class);
        var wfGateway = mock(WorkflowRunGateway.class);
        var agentGateway = mock(AgentRunGateway.class);

        var wfRun = new WorkflowRun();
        wfRun.id = "wf-cancel-1";
        wfRun.workflowId = "wf-1";
        wfRun.versionId = "ver-1";
        wfRun.userId = "u-1";
        wfRun.status = RunStatus.CANCELLED;

        var waitingAgentNode = new WorkflowNodeRun();
        waitingAgentNode.runId = "wf-cancel-1";
        waitingAgentNode.nodeId = "agent-1";
        waitingAgentNode.nodeType = "AGENT";
        waitingAgentNode.childRunId = "child-agent-waiting";
        waitingAgentNode.status = NodeRunStatus.WAITING;

        when(runStore.claim(eq("wf-cancel-1"), any(), any(), any())).thenReturn(Boolean.TRUE);
        when(runStore.get("wf-cancel-1")).thenReturn(Optional.of(wfRun));
        when(runStore.terminate(eq("wf-cancel-1"), any(), any())).thenReturn(Boolean.TRUE);
        when(runStore.findChildren("wf-cancel-1")).thenReturn(List.of());
        when(nodeRunStore.listByRun("wf-cancel-1")).thenReturn(List.of(waitingAgentNode));
        when(nodeRunStore.findWaitingByRun("wf-cancel-1")).thenReturn(List.of(waitingAgentNode));
        when(graphLoader.load("ver-1")).thenReturn(WorkflowGraphParser.parse("""
                {"nodes": [{"id": "start", "type": "START"},
                           {"id": "agent-1", "type": "AGENT", "config": {"agent_id": "agt-1"}},
                           {"id": "end", "type": "END"}],
                 "edges": [{"id": "e0", "source": "start", "target": "agent-1"},
                           {"id": "e1", "source": "agent-1", "target": "end"}]}
            """));

        var runner = new WorkflowRunner();
        runner.runStore = runStore;
        runner.nodeRunStore = nodeRunStore;
        runner.graphLoader = graphLoader;
        runner.workflowRunGateway = wfGateway;
        runner.sandboxService = mock(SandboxService.class);
        runner.notificationService = mock(NotificationService.class);
        runner.setAgentRunGateway(agentGateway);

        assertTrue(runner.advance("wf-cancel-1"));
        verify(agentGateway).cancel("child-agent-waiting");
    }
}
