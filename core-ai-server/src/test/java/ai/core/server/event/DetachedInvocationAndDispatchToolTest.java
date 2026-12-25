package ai.core.server.event;

import ai.core.agent.ExecutionContext;
import ai.core.event.EventTypes;
import ai.core.event.SubscriptionMode;
import ai.core.event.SubscriptionState;
import ai.core.server.agent.AgentDefinitionStore;
import ai.core.server.agent.AgentDependencyAccessPolicy;
import ai.core.server.agent.SubAgentAssembler;
import ai.core.server.domain.AgentDefinition;
import ai.core.server.domain.AgentPublishedConfig;
import ai.core.server.domain.AgentRun;
import ai.core.server.domain.AgentStatus;
import ai.core.server.domain.DefinitionType;
import ai.core.server.domain.TriggerType;
import ai.core.server.run.AgentRunStore;
import ai.core.server.run.AgentRunner;
import ai.core.tool.ToolCallResult;
import ai.core.tool.tools.SubAgentToolCall;
import core.framework.web.exception.BadRequestException;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * @author stephen
 */
class DetachedInvocationAndDispatchToolTest {

    private static AgentDefinition publishedAgent(String id, String name, int timeoutSeconds) {
        var def = new AgentDefinition();
        def.id = id;
        def.name = name;
        def.description = "Worker " + name;
        def.userId = "owner-1";
        def.type = DefinitionType.AGENT;
        def.status = AgentStatus.PUBLISHED;
        def.publishedConfig = new AgentPublishedConfig();
        def.publishedConfig.systemPrompt = "prompt";
        def.publishedConfig.timeoutSeconds = timeoutSeconds;
        AgentDependencyAccessPolicy.markPublishedSkillsValidated(def.publishedConfig);
        return def;
    }

    @Test
    void subscribeThenLaunchCreatesRunSubscribesThenSubmitsAndCleansUpOnSubFailure() {
        var defStore = mock(AgentDefinitionStore.class);
        var runStore = mock(AgentRunStore.class);
        var runner = mock(AgentRunner.class);
        var subService = mock(EventSubscriptionService.class);
        var config = new EventSubscriptionConfig();

        var target = publishedAgent("sub-1", "research-agent", 900);
        var parent = publishedAgent("parent-1", "coordinator", 600);
        parent.publishedConfig.subAgentIds = List.of("sub-1");
        parent.publishedConfig.subAgentDispatchIds = List.of("sub-1");

        when(defStore.get("sub-1")).thenReturn(Optional.of(target));
        when(subService.subscribeInternal(any(), any(), eq(true))).thenAnswer(inv -> {
            SubscribeRequest req = inv.getArgument(0);
            return new SubscribeResponse("sub_evt_1", SubscriptionState.ACTIVE,
                    Instant.now().plusSeconds(req.expiresInSeconds()),
                    req.targetSubjectType(), req.targetSubjectId(), req.eventTypes(), req.mode(), false, "PENDING");
        });

        var service = new DetachedAgentInvocationService(defStore, runStore, runner, subService, config);
        var result = service.launch(DetachedAgentInvocationService.LaunchRequest.ofSession(
                parent, "sub-1", "analyze data", "user-1", "sess-1"));

        var runCaptor = ArgumentCaptor.forClass(AgentRun.class);
        verify(runStore).insert(runCaptor.capture());
        assertEquals(result.runId(), runCaptor.getValue().id);
        assertEquals(TriggerType.SUBAGENT, runCaptor.getValue().triggeredBy);
        assertEquals("sess-1", runCaptor.getValue().parentSessionId);
        verify(runner).submitPreparedRun(runCaptor.getValue(), target);

        var subCaptor = ArgumentCaptor.forClass(SubscribeRequest.class);
        verify(subService).subscribeInternal(subCaptor.capture(), any(), eq(true));
        assertEquals(EventTypes.SUBJECT_AGENT_RUN, subCaptor.getValue().targetSubjectType());
        assertEquals(result.runId(), subCaptor.getValue().targetSubjectId());
        assertEquals(4500L, subCaptor.getValue().expiresInSeconds());
        assertEquals(SubscriptionMode.ONCE, subCaptor.getValue().mode());

        // When subscription fails, pending run is cleaned up and runner is NOT invoked
        var failingSub = mock(EventSubscriptionService.class);
        when(failingSub.subscribeInternal(any(), any(), eq(true)))
                .thenThrow(new BadRequestException("quota exceeded", "SUBSCRIPTION_QUOTA_EXCEEDED"));
        var runStore2 = mock(AgentRunStore.class);
        var runner2 = mock(AgentRunner.class);
        var service2 = new DetachedAgentInvocationService(defStore, runStore2, runner2, failingSub, config);

        assertThrows(BadRequestException.class, () -> service2.launch(
                DetachedAgentInvocationService.LaunchRequest.ofSession(parent, "sub-1", "go", "user-1", "sess-1")));
        verify(runStore2).deleteIfPending(any());
        verify(runner2, never()).submitPreparedRun(any(), any());
    }

    @Test
    @SuppressFBWarnings("RFI_SET_ACCESSIBLE")
    void assemblesMixedNormalAndDispatchToolsAndRejectsCollisions() throws Exception {
        var defStore = mock(AgentDefinitionStore.class);
        var workerA = publishedAgent("a", "worker-a", 600);
        var workerB = publishedAgent("b", "worker-b", 600);
        var colliding = publishedAgent("c", "dispatch_worker-a", 600);
        when(defStore.get("a")).thenReturn(Optional.of(workerA));
        when(defStore.get("b")).thenReturn(Optional.of(workerB));
        when(defStore.get("c")).thenReturn(Optional.of(colliding));

        var assembler = new SubAgentAssembler();
        var field = SubAgentAssembler.class.getDeclaredField("agentDefinitionStore");
        field.setAccessible(true);
        field.set(assembler, defStore);

        var invocationService = mock(DetachedAgentInvocationService.class);
        when(invocationService.launch(any())).thenReturn(new DetachedAgentInvocationService.LaunchResult("run-99", "sub-99", false));
        assembler.setDetachedAgentInvocationService(invocationService);

        var parent = publishedAgent("parent", "main", 600);
        var mixed = assembler.assembleForSession(parent, List.of("a", "b"), List.of("a", "not-in-subagents"), "sess-1", "user-1");
        assertEquals(3, mixed.size());
        assertEquals("worker-a", mixed.get(0).getName());
        assertInstanceOf(ConsultSubAgentToolCall.class, mixed.get(0));
        assertEquals("dispatch_worker-a", mixed.get(1).getName());
        assertInstanceOf(DispatchSubAgentToolCall.class, mixed.get(1));
        assertEquals("worker-b", mixed.get(2).getName());
        assertInstanceOf(SubAgentToolCall.class, mixed.get(2));

        // Executing dispatch tool returns ASYNC_LAUNCHED with runId
        var ctx = ExecutionContext.builder().sessionId("sess-1").userId("user-1").build();
        var execResult = mixed.get(1).execute("{\"query\":\"run long job\"}", ctx);
        assertEquals(ToolCallResult.Status.ASYNC_LAUNCHED, execResult.getStatus());
        assertEquals("run-99", execResult.getTaskId());
        assertTrue(execResult.getResult().contains("run-99"));

        // Name collision between dispatch_worker-a and a normal subagent literally named dispatch_worker-a
        assertThrows(IllegalArgumentException.class,
                () -> assembler.assembleForSession(parent, List.of("a", "c"), List.of("a"), "sess-1", "user-1"));
    }
}
