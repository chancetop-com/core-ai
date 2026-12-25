package ai.core.server.async;

import ai.core.api.server.async.AsyncInvocationStatus;
import ai.core.api.server.run.LLMCallRequest;
import ai.core.server.approval.ApprovalHostType;
import ai.core.server.approval.CheckpointResumeState;
import ai.core.server.approval.ToolApprovalCheckpointRecord;
import ai.core.server.approval.ToolApprovalRecord;
import ai.core.server.approval.ToolApprovalService;
import ai.core.server.approval.ToolApprovalStatus;
import ai.core.server.approval.ToolApprovalStore;
import ai.core.server.domain.AgentRun;
import ai.core.server.run.AgentRunApprovalCheckpointCodec;
import ai.core.server.run.AgentRunExecutionCore;
import ai.core.server.run.AgentTranscriptBuilder;

import java.time.ZonedDateTime;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;

/**
 * Coordinates approval pause/resume transitions inside {@link AsyncInvocationWorker}.
 *
 * @author Stephen
 */
final class AsyncWorkerApprovalHelper {
    static ResumeContext findResumable(String runId, ToolApprovalStore store) {
        if (runId == null || store == null) return null;
        var cp = store.findCheckpoint(ApprovalHostType.AGENT_RUN, runId).orElse(null);
        if (cp == null || cp.invocationId == null) return null;
        var approval = store.findApproval(cp.approvalId).orElse(null);
        if (approval == null) return null;
        if (approval.status == ToolApprovalStatus.APPROVED
                || approval.status == ToolApprovalStatus.REJECTED
                || approval.status == ToolApprovalStatus.EXPIRED) {
            return new ResumeContext(cp, approval);
        }
        return null;
    }

    static AgentRunExecutionCore.ExecutionOutcome executeOrResume(ExecuteParams params) {
        if (params.resumeCtx() != null) {
            var definition = AgentRunApprovalCheckpointCodec.decodeDefinition(params.resumeCtx().checkpoint());
            return params.executionCore().resume(new AgentRunExecutionCore.ResumeRequest(
                    params.runEntity(), definition, params.attachments(), params.payload().timeoutSeconds,
                    params.resumeCtx().checkpoint(), params.resumeCtx().approval(),
                    params.approvalStore(), params.cancelCheck()));
        }
        return params.executionCore().execute(new AgentRunExecutionCore.ExecutionRequest(
                params.runEntity(), params.payload().definition, params.attachments(),
                params.payload().timeoutSeconds, params.cancelCheck()));
    }

    static void parkInvocation(ParkParams params) {
        var capture = params.outcome().pauseCapture();
        var approvalService = params.approvalService();
        if (capture == null || approvalService == null || capture.pauseState() == null) {
            var data = new AsyncInvocationFinalizer.FinalizationData(
                    AsyncInvocationStatus.FAILED, null, AsyncErrorCodes.EXECUTION_FAILED,
                    "APPROVAL_PERSIST_FAILED", Boolean.FALSE, false, null,
                    params.outcome().tokenUsage(), params.outcome().transcript(), params.outcome().traceId(), ZonedDateTime.now());
            params.finalizer().finalizeWithEpoch(params.invocation(), data);
            return;
        }
        int prevVersion = params.priorResume() != null && params.priorResume().checkpoint().checkpointVersion != null
                ? params.priorResume().checkpoint().checkpointVersion : 0;
        var definition = params.priorResume() != null
                ? AgentRunApprovalCheckpointCodec.decodeDefinition(params.priorResume().checkpoint())
                : params.payload().definition;
        var records = AgentRunApprovalCheckpointCodec.buildRecords(new AgentRunApprovalCheckpointCodec.PauseContext(
                params.runEntity(), definition, capture.agent(), capture.pauseState(), capture.agentPersistenceJson(),
                Map.of(), params.attachments(), null, params.invocation().id, prevVersion,
                capture.parentTraceId(), capture.parentSpanId(), params.approvalService().now()));
        params.runEntity().transcript = AgentTranscriptBuilder.fromPausedAgent(capture.agent(),
                records.approval().approvalId, records.approval().waitExpiresAt);
        var pageUrl = params.approvalService().approvalPageUrl(records.approval().approvalId);
        params.finalizer().parkForApprovalWithEpoch(params.invocation(), records.approval(), records.checkpoint(),
                params.runEntity(), pageUrl, params.approvalService());
    }

    static void markResumedCheckpointTerminal(ResumeContext resumeCtx, AgentRunExecutionCore.ExecutionOutcome outcome,
                                              ToolApprovalStore store) {
        if (resumeCtx == null || store == null) return;
        var state = outcome.status() == AgentRunExecutionCore.Status.SUCCEEDED
                ? CheckpointResumeState.COMPLETED
                : outcome.status() == AgentRunExecutionCore.Status.CANCELLED
                        ? CheckpointResumeState.CANCELLED
                        : CheckpointResumeState.FAILED;
        store.markCheckpointTerminal(ApprovalHostType.AGENT_RUN, resumeCtx.checkpoint().hostId,
                state, outcome.errorMessage(), ZonedDateTime.now());
    }

    private AsyncWorkerApprovalHelper() {
    }

    record ResumeContext(ToolApprovalCheckpointRecord checkpoint, ToolApprovalRecord approval) {
    }

    record ExecuteParams(AgentRunExecutionCore executionCore, AgentRun runEntity, AsyncDispatchPayload payload,
                         List<LLMCallRequest.Attachment> attachments, ResumeContext resumeCtx,
                         ToolApprovalStore approvalStore, BooleanSupplier cancelCheck) {
    }

    record ParkParams(AsyncInvocation invocation, AgentRun runEntity, AsyncDispatchPayload payload,
                      List<LLMCallRequest.Attachment> attachments, AgentRunExecutionCore.ExecutionOutcome outcome,
                      ResumeContext priorResume, AsyncInvocationFinalizer finalizer, ToolApprovalService approvalService) {
    }
}
