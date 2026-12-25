package ai.core.server.async;

import ai.core.api.server.async.AsyncInvocationStatus;
import ai.core.server.approval.ApprovalHostType;
import ai.core.server.approval.CheckpointResumeState;
import ai.core.server.approval.ToolApprovalRecord;
import ai.core.server.approval.ToolApprovalStore;
import ai.core.server.approval.ToolExecutionState;
import ai.core.server.run.AgentRunStore;
import ai.core.server.trace.TraceStore;
import ai.core.server.trace.domain.Trace;
import ai.core.server.trace.domain.TraceStatus;
import core.framework.inject.Inject;
import core.framework.scheduler.Job;
import core.framework.scheduler.JobContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.ZonedDateTime;

/**
 * Reaps expired leases and queued deadlines for durable asynchronous invocations. Safely requeues
 * invocations that never left {@code LEASED}, reconciles expired {@code RUNNING} leases from
 * terminal OTel traces when available, and otherwise terminates them as {@code UNKNOWN} without
 * automatic rerun.
 *
 * @author xander
 */
public class AsyncLeaseReaperJob implements Job {
    private static final Logger LOGGER = LoggerFactory.getLogger(AsyncLeaseReaperJob.class);
    private static final int BATCH_SIZE = 100;

    @Inject
    AsyncInvocationStore invocationStore;
    @Inject
    AgentRunStore agentRunStore;
    @Inject
    TraceStore traceStore;
    @Inject
    AsyncInvocationFinalizer finalizer;
    private volatile ToolApprovalStore toolApprovalStore;

    public void setToolApprovalStore(ToolApprovalStore toolApprovalStore) {
        this.toolApprovalStore = toolApprovalStore;
    }

    @Override
    public void execute(JobContext context) {
        reap();
    }

    public void reap() {
        int expiredDeadlines = reapExpiredQueuedDeadlines();
        int recoveredLeases = reapExpiredLeases();
        if (expiredDeadlines > 0 || recoveredLeases > 0) {
            LOGGER.info("reaped async invocations, expiredDeadlines={}, recoveredLeases={}",
                    expiredDeadlines, recoveredLeases);
        }
    }

    private int reapExpiredQueuedDeadlines() {
        int count = 0;
        var now = ZonedDateTime.now();
        for (var invocation : invocationStore.findExpiredQueuedPastDeadline(BATCH_SIZE)) {
            if (finalizer.finalizeQueuedDeadlineExpired(invocation, now)) {
                count++;
            }
        }
        return count;
    }

    private int reapExpiredLeases() {
        int count = 0;
        for (var invocation : invocationStore.findExpiredLeases(BATCH_SIZE)) {
            var executingApproval = findExecutingApproval(invocation);
            if (executingApproval != null) {
                if (failClosedExecutingApproval(invocation, executingApproval)) {
                    count++;
                }
                continue;
            }
            if (invocation.state == AsyncInvocationStatus.LEASED) {
                if (invocationStore.requeueExpiredLeased(invocation.id, invocation.epoch)) {
                    LOGGER.info("requeued expired leased invocation, invocationId={}, epoch={}",
                            invocation.id, invocation.epoch);
                    count++;
                }
            } else if (reconcileOrMarkUnknown(invocation)) {
                count++;
            }
        }
        return count;
    }

    private ToolApprovalRecord findExecutingApproval(AsyncInvocation invocation) {
        if (toolApprovalStore == null || invocation.runId == null || invocation.runId.isBlank()) return null;
        return toolApprovalStore.findByHost(ApprovalHostType.AGENT_RUN, invocation.runId).stream()
                .filter(r -> r.executionState == ToolExecutionState.EXECUTING)
                .findFirst()
                .orElse(null);
    }

    private boolean failClosedExecutingApproval(AsyncInvocation invocation, ToolApprovalRecord approval) {
        var now = ZonedDateTime.now();
        var err = "EXECUTION_UNKNOWN: async worker lease expired while approved tool '" + approval.toolName + "' was executing";
        toolApprovalStore.markExecutionUnknown(approval.approvalId, err, now);
        toolApprovalStore.markCheckpointTerminal(ApprovalHostType.AGENT_RUN, invocation.runId,
                CheckpointResumeState.FAILED, err, now);
        var data = new AsyncInvocationFinalizer.FinalizationData(
                AsyncInvocationStatus.UNKNOWN, null, AsyncErrorCodes.EXECUTION_OUTCOME_UNKNOWN,
                err, Boolean.FALSE, true, null, null, null, resolveTraceId(invocation), now);
        boolean finalized = finalizer.finalizeWithEpoch(invocation, data);
        if (finalized) {
            LOGGER.error("fail-closed EXECUTION_UNKNOWN after async worker lease expired, invocationId={}, runId={}, approvalId={}",
                    invocation.id, invocation.runId, approval.approvalId);
        }
        return finalized;
    }

    private boolean reconcileOrMarkUnknown(AsyncInvocation invocation) {
        var traceId = resolveTraceId(invocation);
        var trace = traceId != null && !traceId.isBlank() ? traceStore.findByTraceId(traceId) : null;
        var data = buildRecoveryFinalization(trace, traceId);
        boolean finalized = finalizer.finalizeWithEpoch(invocation, data);
        if (finalized) {
            LOGGER.warn("reaped expired active invocation, invocationId={}, runId={}, finalState={}, epoch={}",
                    invocation.id, invocation.runId, data.status(), invocation.epoch);
        }
        return finalized;
    }

    private String resolveTraceId(AsyncInvocation invocation) {
        if (invocation.traceId != null && !invocation.traceId.isBlank()) {
            return invocation.traceId;
        }
        if (invocation.runId == null || agentRunStore == null) return null;
        return agentRunStore.get(invocation.runId).map(run -> run.traceId).orElse(null);
    }

    private AsyncInvocationFinalizer.FinalizationData buildRecoveryFinalization(Trace trace, String traceId) {
        var now = ZonedDateTime.now();
        if (trace != null && trace.status == TraceStatus.COMPLETED) {
            return new AsyncInvocationFinalizer.FinalizationData(
                    AsyncInvocationStatus.SUCCEEDED, trace.output, null, null,
                    Boolean.FALSE, false, null, null, null, traceId,
                    trace.completedAt != null ? trace.completedAt : now);
        }
        if (trace != null && trace.status == TraceStatus.ERROR) {
            var message = trace.errorMessage != null && !trace.errorMessage.isBlank()
                    ? trace.errorMessage
                    : "execution failed before worker reported status";
            return new AsyncInvocationFinalizer.FinalizationData(
                    AsyncInvocationStatus.FAILED, null, AsyncErrorCodes.EXECUTION_FAILED, message,
                    Boolean.FALSE, true, null, null, null, traceId,
                    trace.completedAt != null ? trace.completedAt : now);
        }
        if (trace != null && trace.status == TraceStatus.CANCELLED) {
            return new AsyncInvocationFinalizer.FinalizationData(
                    AsyncInvocationStatus.CANCELLED, null, AsyncErrorCodes.CANCELLED, "execution cancelled",
                    Boolean.FALSE, true, null, null, null, traceId,
                    trace.completedAt != null ? trace.completedAt : now);
        }
        return new AsyncInvocationFinalizer.FinalizationData(
                AsyncInvocationStatus.UNKNOWN, null, AsyncErrorCodes.EXECUTION_OUTCOME_UNKNOWN,
                "execution outcome unknown after worker lease expired",
                Boolean.FALSE, true, null, null, null, traceId, now);
    }
}
