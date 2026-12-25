package ai.core.server.run;

import ai.core.agent.Agent;
import ai.core.agent.CancelReason;
import ai.core.server.domain.AgentRun;
import ai.core.server.event.AgentRunLifecycleTransitions;
import ai.core.server.messaging.RpcClient;
import ai.core.server.messaging.SessionCommand;
import ai.core.server.messaging.SessionOwnershipRegistry;
import core.framework.inject.Inject;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Duration;
import java.time.ZonedDateTime;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/**
 * Cancels agent runs of the {@link AgentRunner} path. The pod that owns the run interrupts the executing
 * agent; any other pod routes the cancel to it over RPC and falls back to a local DB-only cancel when the
 * owner pod is unreachable.
 *
 * @author stephen
 */
public class AgentRunCanceller {
    private static final Logger LOGGER = LoggerFactory.getLogger(AgentRunCanceller.class);
    private static final Duration RPC_TIMEOUT = Duration.ofSeconds(5);

    private final Map<String, Agent> runningAgents = new ConcurrentHashMap<>();
    private volatile Consumer<AgentRun> workflowWakeCallback;

    @Inject
    SessionOwnershipRegistry ownershipRegistry;
    @Inject
    RpcClient rpcClient;
    @Inject
    AgentRunStore agentRunStore;
    @Inject
    AgentRunLifecycleTransitions lifecycleTransitions;
    @Inject
    RunCompletionRegistry completions = new RunCompletionRegistry();

    public void setWorkflowWakeCallback(Consumer<AgentRun> workflowWakeCallback) {
        this.workflowWakeCallback = workflowWakeCallback;
    }

    public void register(String runId, Agent agent) {
        runningAgents.put(runId, agent);
    }

    public void unregister(String runId) {
        runningAgents.remove(runId);
    }

    public void cancel(String runId) {
        var owner = ownershipRegistry != null ? ownershipRegistry.getOwner(runId) : null;
        if (owner != null && rpcClient != null && !owner.equals(ownershipRegistry.getHostname())) {
            try {
                Map<?, ?> result = rpcClient.callToPod(owner, SessionCommand.cancelAgentRun(runId, rpcClient.newRequestId()),
                    Map.class, RPC_TIMEOUT);
                if (result != null && Boolean.TRUE.equals(result.get("cancelled"))) {
                    completions.complete(runId);
                    return;
                }
            } catch (RuntimeException e) {
                LOGGER.warn("cross-pod cancel rpc failed, falling back to local cancel, runId={}, owner={}", runId, owner, e);
            }
        }
        cancelLocal(runId);
    }

    // marks the run CANCELLED and interrupts the agent when this pod is the one executing it
    public boolean cancelLocal(String runId) {
        var transitions = lifecycleTransitions != null
            ? lifecycleTransitions : AgentRunLifecycleTransitions.withoutEvents(agentRunStore);
        var cancelled = transitions.cancelInTransaction(runId, ZonedDateTime.now());
        if (cancelled) {
            completions.complete(runId);
            var callback = workflowWakeCallback;
            if (callback != null && agentRunStore != null) {
                agentRunStore.get(runId).ifPresent(callback);
            }
        }
        var agent = runningAgents.get(runId);
        if (agent != null) agent.cancel(CancelReason.USER_CANCELLED);
        return cancelled;
    }
}
