package ai.core.server.run;

import ai.core.agent.Agent;
import ai.core.agent.CancelReason;
import ai.core.server.messaging.CommandType;
import ai.core.server.messaging.RpcClient;
import ai.core.server.messaging.SessionCommand;
import ai.core.server.messaging.SessionOwnershipRegistry;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.Duration;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class AgentRunCancellerTest {
    @Test
    void onlyCommittedCancellationWakesLocalWaiters() {
        var canceller = canceller();
        var pending = canceller.completions.register("run-1");
        when(canceller.agentRunStore.cancelIfUnfinished(any(), any())).thenReturn(Boolean.FALSE, Boolean.TRUE);
        assertFalse(canceller.cancelLocal("run-1"));
        assertFalse(pending.isDone());
        assertTrue(canceller.cancelLocal("run-1"));
        assertTrue(pending.isDone());
        assertNull(canceller.completions.future("run-1"));
    }

    @Test
    void cancelRoutesToTheOwningPodWhenAnotherPodRunsTheAgent() {
        var canceller = canceller();
        var ownership = mock(SessionOwnershipRegistry.class);
        var rpcClient = mock(RpcClient.class);
        canceller.ownershipRegistry = ownership;
        canceller.rpcClient = rpcClient;
        when(ownership.getOwner("run-1")).thenReturn("pod-a");
        when(ownership.getHostname()).thenReturn("pod-b");
        when(rpcClient.newRequestId()).thenReturn("req-1");
        when(rpcClient.callToPod(eq("pod-a"), any(SessionCommand.class), eq(Map.class), any(Duration.class)))
            .thenReturn(Map.of("cancelled", Boolean.TRUE));

        var pending = canceller.completions.register("run-1");
        canceller.cancel("run-1");
        assertTrue(pending.isDone());
        assertNull(canceller.completions.future("run-1"));

        var command = ArgumentCaptor.forClass(SessionCommand.class);
        verify(rpcClient).callToPod(eq("pod-a"), command.capture(), eq(Map.class), any(Duration.class));
        assertEquals(CommandType.CANCEL_AGENT_RUN, command.getValue().type());
        assertEquals("run-1", command.getValue().sessionId());
        assertEquals("req-1", command.getValue().requestId());
        verify(canceller.agentRunStore, never()).cancelIfUnfinished(any(), any());
    }

    @Test
    void cancelFallsBackToLocalCancelWhenOwnerRpcFails() {
        var canceller = canceller();
        var ownership = mock(SessionOwnershipRegistry.class);
        var rpcClient = mock(RpcClient.class);
        canceller.ownershipRegistry = ownership;
        canceller.rpcClient = rpcClient;
        when(ownership.getOwner("run-1")).thenReturn("pod-a");
        when(ownership.getHostname()).thenReturn("pod-b");
        when(rpcClient.newRequestId()).thenReturn("req-1");
        when(rpcClient.callToPod(eq("pod-a"), any(SessionCommand.class), eq(Map.class), any(Duration.class)))
            .thenThrow(new RuntimeException("connect timeout"));
        when(canceller.agentRunStore.cancelIfUnfinished(any(), any())).thenReturn(Boolean.TRUE);

        canceller.cancel("run-1");

        verify(canceller.agentRunStore).cancelIfUnfinished(eq("run-1"), any());
    }

    @Test
    void cancelFallsBackToLocalCancelWhenOwnerPodDidNotCancel() {
        var canceller = canceller();
        var ownership = mock(SessionOwnershipRegistry.class);
        var rpcClient = mock(RpcClient.class);
        canceller.ownershipRegistry = ownership;
        canceller.rpcClient = rpcClient;
        when(ownership.getOwner("run-1")).thenReturn("pod-a");
        when(ownership.getHostname()).thenReturn("pod-b");
        when(rpcClient.newRequestId()).thenReturn("req-1");
        when(rpcClient.callToPod(eq("pod-a"), any(SessionCommand.class), eq(Map.class), any(Duration.class)))
            .thenReturn(Map.of("cancelled", Boolean.FALSE));
        when(canceller.agentRunStore.cancelIfUnfinished(any(), any())).thenReturn(Boolean.TRUE);

        canceller.cancel("run-1");

        verify(canceller.agentRunStore).cancelIfUnfinished(eq("run-1"), any());
    }

    @Test
    void cancelStaysLocalWhenThisPodOwnsTheRun() {
        var canceller = canceller();
        var ownership = mock(SessionOwnershipRegistry.class);
        var rpcClient = mock(RpcClient.class);
        canceller.ownershipRegistry = ownership;
        canceller.rpcClient = rpcClient;
        when(ownership.getOwner("run-1")).thenReturn("pod-b");
        when(ownership.getHostname()).thenReturn("pod-b");
        when(canceller.agentRunStore.cancelIfUnfinished(any(), any())).thenReturn(Boolean.TRUE);

        canceller.cancel("run-1");

        verify(canceller.agentRunStore).cancelIfUnfinished(eq("run-1"), any());
        verifyNoInteractions(rpcClient);
    }

    @Test
    void cancelLocalInterruptsTheAgentRegisteredOnThisPod() {
        var canceller = canceller();
        var agent = mock(Agent.class);
        when(canceller.agentRunStore.cancelIfUnfinished(any(), any())).thenReturn(Boolean.TRUE);
        canceller.register("run-1", agent);

        canceller.cancelLocal("run-1");

        verify(canceller.agentRunStore).cancelIfUnfinished(eq("run-1"), any());
        verify(agent).cancel(CancelReason.USER_CANCELLED);
    }

    @Test
    void unregisteredAgentIsNotTouched() {
        var canceller = canceller();
        var agent = mock(Agent.class);
        when(canceller.agentRunStore.cancelIfUnfinished(any(), any())).thenReturn(Boolean.FALSE);
        canceller.register("run-1", agent);
        canceller.unregister("run-1");

        canceller.cancelLocal("run-1");

        verifyNoInteractions(agent);
    }

    private AgentRunCanceller canceller() {
        var canceller = new AgentRunCanceller();
        canceller.agentRunStore = mock(AgentRunStore.class);
        return canceller;
    }
}
