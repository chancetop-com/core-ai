package ai.core.server.workflow;

import ai.core.server.apiuser.ApiUserQuotaService;
import ai.core.server.apiuser.QuotaExceededException;
import ai.core.server.domain.TriggerType;
import ai.core.server.domain.WorkflowDefinition;
import ai.core.server.domain.WorkflowRun;
import ai.core.server.workflow.executor.AgentExecutor;
import ai.core.server.workflow.executor.RetryingNodeExecutor;
import ai.core.workflow.engine.WorkflowGraph;
import ai.core.workflow.engine.WorkflowNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * @author Xander
 */
class WorkflowSpendingLimitTest {
    private static final String MESSAGE = "daily spending limit of $5.00 reached";
    private ApiUserQuotaService quotaService;

    @BeforeEach
    void setUp() {
        quotaService = mock(ApiUserQuotaService.class);
        doThrow(new QuotaExceededException(MESSAGE)).when(quotaService).checkCostQuota("user-1");
    }

    @Test
    void refusesATestRunBeforeAnythingIsStored() {
        var definition = new WorkflowDefinition();
        definition.id = "workflow-1";
        definition.userId = "user-1";
        var service = new WorkflowRunService();
        service.definitionStore = mock(WorkflowDefinitionStore.class);
        when(service.definitionStore.get("workflow-1")).thenReturn(Optional.of(definition));
        service.runStore = mock(WorkflowRunStore.class);
        service.publishService = mock(WorkflowPublishService.class);
        service.apiUserQuotaService = quotaService;

        assertThrows(QuotaExceededException.class, () -> service.createPreviewRun("workflow-1", "{}", TriggerType.API, "user-1"));

        verifyNoInteractions(service.runStore, service.publishService);
    }

    @Test
    void failsTheNodeWithoutRetryingWhenTheLimitIsReachedDuringTheRun() {
        var run = new WorkflowRun();
        run.id = "run-1";
        run.userId = "user-1";
        run.input = "{}";
        var node = new WorkflowNode("summarize", "AGENT", List.of(), Map.of("agent_id", "agent-1", "retry_interval_ms", 1));
        var context = new NodeContext(new WorkflowGraph(List.of(), List.of()), run, node, List.of(), new VariablePool(Map.of(), run.input));
        var gateway = mock(AgentRunGateway.class);
        when(gateway.startChildRun(any(), any(), any(), any())).thenThrow(new QuotaExceededException(MESSAGE));

        var outcome = new RetryingNodeExecutor(new AgentExecutor(gateway)).execute(context);

        var failure = assertInstanceOf(NodeOutcome.Fail.class, outcome);
        assertEquals(MESSAGE, failure.error());
        assertFalse(failure.retryable());
        verify(gateway).startChildRun(any(), any(), any(), any());
        verify(gateway, never()).awaitResult(any());
    }
}
