package ai.core.server.run;

import ai.core.server.approval.ApprovalHostType;
import ai.core.server.approval.ToolApprovalCheckpointRecord;
import ai.core.server.approval.ToolApprovalHostAdapter;
import ai.core.server.approval.ToolApprovalRecord;
import ai.core.server.async.AsyncInvocationFinalizer;
import ai.core.server.async.AsyncInvocationStore;
import ai.core.server.domain.AgentRun;
import core.framework.inject.Inject;

import java.time.ZonedDateTime;
import java.util.function.Consumer;

/**
 * Bridges host-agnostic approval resume and expiry callbacks to {@link AgentRunner}
 * and durable {@link AsyncInvocationFinalizer}.
 *
 * @author Stephen
 */
public class AgentRunApprovalHostAdapter implements ToolApprovalHostAdapter {
    @Inject
    public AgentRunner agentRunner;

    private volatile AsyncInvocationStore asyncInvocationStore;
    private volatile AsyncInvocationFinalizer asyncInvocationFinalizer;

    public void setAsyncInvocationSupport(AsyncInvocationStore store, AsyncInvocationFinalizer finalizer) {
        this.asyncInvocationStore = store;
        this.asyncInvocationFinalizer = finalizer;
    }

    public void setWorkflowWakeCallback(Consumer<AgentRun> callback) {
        agentRunner.approvalSupport().setWorkflowWakeCallback(callback);
    }

    @Override
    public ApprovalHostType hostType() {
        return ApprovalHostType.AGENT_RUN;
    }

    @Override
    public void resume(ToolApprovalCheckpointRecord checkpoint, ToolApprovalRecord approval) {
        agentRunner.approvalSupport().resumeFromCheckpoint(checkpoint, approval);
    }

    @Override
    public void onExplicitWaitTimeoutTerminate(ToolApprovalCheckpointRecord checkpoint, ToolApprovalRecord approval) {
        if (approval.invocationId != null && asyncInvocationStore != null && asyncInvocationFinalizer != null) {
            asyncInvocationStore.findById(approval.invocationId).ifPresent(inv ->
                    asyncInvocationFinalizer.finalizeWaitingApprovalExpired(inv,
                            "tool approval wait timed out for tool '" + approval.toolName + "'", ZonedDateTime.now()));
            return;
        }
        agentRunner.approvalSupport().onExplicitWaitTimeoutTerminate(checkpoint, approval);
    }

    @Override
    public void onExecutionUnknownFailClosed(ToolApprovalCheckpointRecord checkpoint, ToolApprovalRecord approval, String error) {
        agentRunner.approvalSupport().onExecutionUnknownFailClosed(checkpoint, approval, error);
    }
}
