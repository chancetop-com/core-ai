package ai.core.server.run;

import ai.core.agent.Agent;
import ai.core.agent.CancelReason;
import ai.core.agent.MaxTurnsExceededException;
import ai.core.agent.NodeStatus;
import ai.core.api.server.run.LLMCallRequest;
import ai.core.sandbox.Sandbox;
import ai.core.server.approval.ApprovalHostType;
import ai.core.server.approval.ApprovalResumeDispatcher;
import ai.core.server.approval.CheckpointResumeState;
import ai.core.server.approval.ToolApprovalCheckpointRecord;
import ai.core.server.approval.ToolApprovalRecord;
import ai.core.server.domain.AgentDefinition;
import ai.core.server.domain.AgentRun;
import ai.core.server.domain.ChannelTarget;
import ai.core.server.domain.RunStatus;
import ai.core.server.domain.TriggerType;
import ai.core.tool.approval.AgentHarnessSnapshot;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.ZonedDateTime;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * Handles pause checkpointing, 6-step resume registration, explicit timeout termination,
 * and fail-closed recovery for {@code AGENT_RUN} hosts driven by {@link AgentRunner}.
 *
 * @author Stephen
 */
final class AgentRunApprovalSupport {
    private static final int LEASE_RENEW_SECONDS = 15;
    private static final int MIN_RESUME_TIMEOUT_SECONDS = 30;
    private static final Logger LOGGER = LoggerFactory.getLogger(AgentRunApprovalSupport.class);

    private final AgentRunner runner;
    private volatile Consumer<AgentRun> workflowWakeCallback;

    AgentRunApprovalSupport(AgentRunner runner) {
        this.runner = runner;
    }

    void setWorkflowWakeCallback(Consumer<AgentRun> workflowWakeCallback) {
        this.workflowWakeCallback = workflowWakeCallback;
    }

    private void notifyWorkflowWake(String runId) {
        var callback = workflowWakeCallback;
        if (callback == null || runId == null) return;
        runner.agentRunStore.get(runId).ifPresent(callback);
    }

    boolean parkPausedRun(ParkRequest req) {
        var approvalService = runner.toolApprovalService;
        var pauseState = req.agent().getExecutionContext() != null ? req.agent().getExecutionContext().getPauseState() : null;
        if (approvalService == null || pauseState == null || pauseState.getPendingApproval() == null) {
            return false;
        }
        var spanIds = AgentRunTracer.currentSpanIds();
        var persistenceJson = AgentRunApprovalCheckpointCodec.serializeAgent(req.agent());
        var now = approvalService.now();
        var records = AgentRunApprovalCheckpointCodec.buildRecords(new AgentRunApprovalCheckpointCodec.PauseContext(
                req.runEntity(), req.definition(), req.agent(), pauseState, persistenceJson, req.variables(),
                req.attachments(), req.channel(), null, req.previousCheckpointVersion(), spanIds[0], spanIds[1], now));

        req.runEntity().transcript = AgentTranscriptBuilder.fromPausedAgent(req.agent(), records.approval().approvalId,
                records.approval().waitExpiresAt);
        AgentHarnessAssembler.populateRunTelemetry(req.runEntity(), req.agent());
        var pageUrl = approvalService.approvalPageUrl(records.approval().approvalId);
        boolean parked;
        try {
            parked = runner.transitions().parkForApprovalInTransaction(
                    req.runEntity(), records.approval(), records.checkpoint(), pageUrl, approvalService);
        } catch (RuntimeException e) {
            LOGGER.error("failed to park run for approval, runId={}", req.runEntity().id, e);
            return false;
        }
        if (!parked) {
            LOGGER.warn("failed to park run for approval, runId={}", req.runEntity().id);
            return false;
        }
        runner.completions.complete(req.runEntity().id);
        return true;
    }

    void resumeFromCheckpoint(ToolApprovalCheckpointRecord checkpoint, ToolApprovalRecord approval) {
        var runEntity = runner.agentRunStore.get(checkpoint.hostId).orElse(null);
        if (runEntity == null) {
            markCheckpointTerminal(checkpoint, CheckpointResumeState.FAILED, "agent run not found");
            return;
        }
        AgentDefinition definition;
        try {
            definition = AgentRunApprovalCheckpointCodec.decodeDefinition(checkpoint);
        } catch (RuntimeException e) {
            failIncompatibleCheckpoint(runEntity, checkpoint, "CHECKPOINT_INCOMPATIBLE: " + e.getMessage());
            return;
        }
        var ctx = new ResumeExecutionContext(
                runEntity, definition, checkpoint, approval,
                AgentRunApprovalCheckpointCodec.decodeVariables(checkpoint),
                AgentRunApprovalCheckpointCodec.decodeAttachments(checkpoint),
                AgentRunApprovalCheckpointCodec.decodeChannelTarget(checkpoint),
                AgentRunApprovalCheckpointCodec.decodeHarness(checkpoint)
        );
        executeResumedRun(ctx);
    }

    private void executeResumedRun(ResumeExecutionContext ctx) {
        var completed = new AtomicBoolean(false);
        Agent agent = null;
        Sandbox sandbox = null;
        ScheduledFuture<?> leaseRenewal = null;
        ScheduledFuture<?> timeout = null;
        try {
            runner.completions.route(ctx.runEntity().id, runner.ownershipRegistry, runner.timeoutScheduler);
            var sandboxConfig = runner.sandboxService.getEffectiveConfig(ctx.definition());
            sandbox = runner.sandboxService.createSandbox(sandboxConfig, ctx.runEntity().id, ctx.definition().userId);
            agent = AgentRunResumeBuilder.buildForResume(runner.builder, new AgentRunResumeBuilder.ResumeBuildParams(
                    ctx.runEntity(), ctx.definition(), sandbox, ctx.variables(), ctx.attachments(),
                    ctx.checkpoint(), ctx.snapshot()));
            runner.runCanceller.register(ctx.runEntity().id, agent);
            if (sandbox != null) runner.runAgents.register(ctx.runEntity().id, agent);
            leaseRenewal = startCheckpointLeaseRenewal(ctx.checkpoint(), agent);
            int remainingTimeout = remainingTimeoutSeconds(ctx.definition(), ctx.checkpoint());
            timeout = runner.scheduleTimeout(ctx.runEntity(), agent, remainingTimeout, completed);
            var resumeInput = AgentRunApprovalCheckpointCodec.buildResumeInput(
                    ctx.checkpoint(), ctx.approval(), agent, runner.toolApprovalStore);
            var output = runner.tracer.resumeAgentWithTrace(ctx.runEntity(), ctx.definition(), agent, resumeInput,
                    ctx.checkpoint().parentTraceId, ctx.checkpoint().parentSpanId);
            handleResumedOutcome(ctx, agent, output, completed);
        } catch (RuntimeException e) {
            handleResumedFailure(ctx.runEntity(), agent, ctx.checkpoint(), completed, e);
        } finally {
            if (timeout != null) timeout.cancel(false);
            if (leaseRenewal != null) leaseRenewal.cancel(false);
            runner.runCanceller.unregister(ctx.runEntity().id);
            if (agent != null) runner.runAgents.unregister(ctx.runEntity().id);
            runner.completions.complete(ctx.runEntity().id);
            if (sandbox != null && !runner.timeoutScheduler.isShutdown()) {
                var trigger = ctx.runEntity().triggeredBy != null ? ctx.runEntity().triggeredBy : TriggerType.MANUAL;
                runner.sandboxReleases().schedule(ctx.runEntity().id, trigger);
            }
        }
    }

    private void handleResumedOutcome(ResumeExecutionContext ctx, Agent agent, String output, AtomicBoolean completed) {
        if (!completed.compareAndSet(false, true)) return;
        var runEntity = ctx.runEntity();
        var cp = ctx.checkpoint();
        if (agent.getNodeStatus() == NodeStatus.WAITING_FOR_USER_APPROVAL) {
            int prevVersion = cp.checkpointVersion != null ? cp.checkpointVersion : 1;
            if (!parkPausedRun(new ParkRequest(runEntity, ctx.definition(), agent,
                    ctx.variables(), ctx.attachments(), ctx.channel(), prevVersion))) {
                runner.builder.updateRunStatus(runEntity, RunStatus.FAILED, null, "APPROVAL_PERSIST_FAILED", agent);
                markCheckpointTerminal(cp, CheckpointResumeState.FAILED, "APPROVAL_PERSIST_FAILED");
            }
            return;
        }
        runner.builder.updateRunStatus(runEntity, RunStatus.COMPLETED, output, null, agent);
        markCheckpointTerminal(cp, CheckpointResumeState.COMPLETED, null);
        runner.builder.extractDatasetRecords(output, ctx.definition(), runEntity.id, runEntity.agentId, runEntity.startedAt);
        if (ctx.channel() != null) {
            runner.channelDelivery().send(runEntity, ctx.channel());
        }
        notifyWorkflowWake(runEntity.id);
    }

    private void handleResumedFailure(AgentRun runEntity, Agent agent, ToolApprovalCheckpointRecord cp,
                                      AtomicBoolean completed, RuntimeException e) {
        if (agent != null && runner.unwrapCause(e) instanceof MaxTurnsExceededException maxTurnsEx) {
            if (completed.compareAndSet(false, true)) {
                runner.builder.updateRunStatus(runEntity, RunStatus.COMPLETED, agent.getOutput(),
                        "max turns reached: " + maxTurnsEx.maxTurns, agent);
                markCheckpointTerminal(cp, CheckpointResumeState.COMPLETED, null);
                notifyWorkflowWake(runEntity.id);
            }
            return;
        }
        if (completed.compareAndSet(false, true)) {
            LOGGER.error("resumed agent run failed, runId={}", runEntity.id, e);
            runner.builder.updateRunStatus(runEntity, RunStatus.FAILED, null, AgentRunErrors.message(e),
                    AgentRunErrors.stackTrace(e), agent);
            markCheckpointTerminal(cp, CheckpointResumeState.FAILED, AgentRunErrors.message(e));
            notifyWorkflowWake(runEntity.id);
        }
    }

    void onExplicitWaitTimeoutTerminate(ToolApprovalCheckpointRecord checkpoint, ToolApprovalRecord approval) {
        var error = "tool approval wait timed out for tool '" + approval.toolName + "'";
        runner.transitions().expireWaitingApprovalInTransaction(approval.hostId, error, ZonedDateTime.now());
        runner.completions.complete(approval.hostId);
        notifyWorkflowWake(approval.hostId);
    }

    void onExecutionUnknownFailClosed(ToolApprovalCheckpointRecord checkpoint, ToolApprovalRecord approval, String error) {
        runner.transitions().failInterruptedInTransaction(approval.hostId, error, ZonedDateTime.now());
        runner.completions.complete(approval.hostId);
        notifyWorkflowWake(approval.hostId);
    }

    private ScheduledFuture<?> startCheckpointLeaseRenewal(ToolApprovalCheckpointRecord cp, Agent agent) {
        var store = runner.toolApprovalStore;
        if (store == null || cp.resumeOwnerPod == null || cp.resumeEpoch == null) return null;
        return runner.timeoutScheduler.scheduleAtFixedRate(() -> {
            if (!store.renewCheckpointLease(ApprovalHostType.AGENT_RUN, cp.hostId, cp.resumeOwnerPod,
                    cp.resumeEpoch, ApprovalResumeDispatcher.CLAIM_LEASE_SECONDS)) {
                LOGGER.warn("lost checkpoint resume lease, cancelling agent, runId={}, epoch={}", cp.hostId, cp.resumeEpoch);
                agent.cancel(CancelReason.REPLACED);
            }
        }, LEASE_RENEW_SECONDS, LEASE_RENEW_SECONDS, TimeUnit.SECONDS);
    }

    private int remainingTimeoutSeconds(AgentDefinition definition, ToolApprovalCheckpointRecord cp) {
        int configured = RunTimeouts.seconds(definition);
        long elapsedSec = cp.activeElapsedMs != null ? Math.max(0L, cp.activeElapsedMs / 1000L) : 0L;
        return (int) Math.max(MIN_RESUME_TIMEOUT_SECONDS, configured - elapsedSec);
    }

    private void failIncompatibleCheckpoint(AgentRun runEntity, ToolApprovalCheckpointRecord cp, String error) {
        runner.transitions().failInterruptedInTransaction(runEntity.id, error, ZonedDateTime.now());
        markCheckpointTerminal(cp, CheckpointResumeState.FAILED, error);
    }

    private void markCheckpointTerminal(ToolApprovalCheckpointRecord cp, CheckpointResumeState state, String error) {
        if (runner.toolApprovalStore != null) {
            runner.toolApprovalStore.markCheckpointTerminal(cp.hostType, cp.hostId, state, error, ZonedDateTime.now());
        }
    }

    record ParkRequest(AgentRun runEntity, AgentDefinition definition, Agent agent, Map<String, Object> variables,
                       List<LLMCallRequest.Attachment> attachments, ChannelTarget channel, int previousCheckpointVersion) {
    }

    private record ResumeExecutionContext(AgentRun runEntity, AgentDefinition definition, ToolApprovalCheckpointRecord checkpoint,
                                          ToolApprovalRecord approval, Map<String, Object> variables,
                                          List<LLMCallRequest.Attachment> attachments, ChannelTarget channel,
                                          AgentHarnessSnapshot snapshot) {
    }
}
