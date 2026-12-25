package ai.core.server.session;

import ai.core.agent.Agent;
import ai.core.agent.AgentPersistence;
import ai.core.agent.CancelReason;
import ai.core.api.server.session.AgentEventListener;
import ai.core.api.server.session.ErrorEvent;
import ai.core.api.server.session.SessionStatus;
import ai.core.api.server.session.ToolApprovalRequestEvent;
import ai.core.api.server.session.TurnCompleteEvent;
import ai.core.api.server.session.sse.SseErrorEvent;
import ai.core.api.server.session.sse.SseStatusChangeEvent;
import ai.core.llm.domain.Usage;
import ai.core.server.a2a.ServerA2AService;
import ai.core.server.approval.ApprovalHostType;
import ai.core.server.approval.ApprovalResumeDispatcher;
import ai.core.server.approval.CheckpointResumeState;
import ai.core.server.approval.ToolApprovalCheckpointRecord;
import ai.core.server.approval.ToolApprovalHostAdapter;
import ai.core.server.approval.ToolApprovalRecord;
import ai.core.server.approval.ToolApprovalStore;
import ai.core.server.messaging.EventPublisher;
import ai.core.server.messaging.PgCommandQueue;
import ai.core.server.messaging.SessionCommand;
import ai.core.server.messaging.SessionOwnershipRegistry;
import ai.core.server.run.AgentRunApprovalCheckpointCodec;
import ai.core.session.InProcessAgentSession;
import core.framework.inject.Inject;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.ZonedDateTime;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Bridges host-agnostic tool approval resume, explicit timeout, and fail-closed recovery
 * to {@link ApprovalHostType#SESSION} hosts, supporting both cross-pod command routing and
 * zero-hold rebuild after idle eviction or pod restart.
 *
 * @author Stephen
 */
public class SessionApprovalHostAdapter implements ToolApprovalHostAdapter {
    private static final int LEASE_RENEW_SECONDS = 15;
    private static final Logger LOGGER = LoggerFactory.getLogger(SessionApprovalHostAdapter.class);

    private static void restoreAgentFromCheckpoint(Agent agent, ToolApprovalCheckpointRecord cp) {
        if (agent == null || cp.agentPersistenceJson == null || cp.agentPersistenceJson.isBlank()) return;
        new AgentPersistence().deserialization(agent, cp.agentPersistenceJson);
        int prompt = cp.tokenInput != null ? (int) Math.min(Integer.MAX_VALUE, cp.tokenInput) : 0;
        int completion = cp.tokenOutput != null ? (int) Math.min(Integer.MAX_VALUE, cp.tokenOutput) : 0;
        double cost = cp.costUsd != null ? cp.costUsd : 0.0;
        if (prompt > 0 || completion > 0 || cost > 0.0) {
            var usage = new Usage(prompt, completion, prompt + completion);
            if (cp.tokenCached != null && cp.tokenCached > 0) {
                var details = new Usage.PromptTokensDetails();
                details.cachedTokens = (int) Math.min(Integer.MAX_VALUE, cp.tokenCached);
                usage.setPromptTokensDetails(details);
            }
            agent.seedTokenUsage(usage, cost);
        }
    }

    @Inject
    public AgentSessionManager sessionManager;
    @Inject
    public SessionOwnershipRegistry ownershipRegistry;
    @Inject
    public PgCommandQueue pgCommandQueue;
    @Inject
    public ToolApprovalStore toolApprovalStore;
    @Inject
    public EventPublisher eventPublisher;

    private final ScheduledExecutorService leaseScheduler = Executors.newScheduledThreadPool(1);
    private volatile ServerA2AService serverA2AService;

    public void setServerA2AService(ServerA2AService serverA2AService) {
        this.serverA2AService = serverA2AService;
    }

    public void shutdown() {
        leaseScheduler.shutdownNow();
    }

    @Override
    public ApprovalHostType hostType() {
        return ApprovalHostType.SESSION;
    }

    @Override
    public void resume(ToolApprovalCheckpointRecord checkpoint, ToolApprovalRecord approval) {
        var sessionId = checkpoint.hostId;
        var owner = ownershipRegistry != null ? ownershipRegistry.getOwner(sessionId) : null;
        var localHost = ownershipRegistry != null ? ownershipRegistry.getHostname() : null;
        if (pgCommandQueue != null && owner != null && !owner.equals(localHost)) {
            var cmd = SessionCommand.resumeApproval(sessionId, approval.expectedApproverId,
                    approval.approvalId, checkpoint.resumeEpoch != null ? checkpoint.resumeEpoch : 0L);
            pgCommandQueue.publish(cmd, owner);
            LOGGER.info("routed session approval resume to owner pod, sessionId={}, approvalId={}, targetPod={}",
                    sessionId, approval.approvalId, owner);
            return;
        }
        if (ownershipRegistry != null) {
            ownershipRegistry.claimOrRenew(sessionId);
        }
        executeLocalResume(sessionId, approval.approvalId, checkpoint.resumeEpoch != null ? checkpoint.resumeEpoch : 0L);
    }

    public void executeLocalResume(String sessionId, String approvalId, long resumeEpoch) {
        var checkpoint = toolApprovalStore.findCheckpoint(ApprovalHostType.SESSION, sessionId).orElse(null);
        var approval = toolApprovalStore.findApproval(approvalId).orElse(null);
        if (checkpoint == null || approval == null
                || checkpoint.resumeState != CheckpointResumeState.CLAIMED
                || checkpoint.resumeEpoch == null || checkpoint.resumeEpoch != resumeEpoch
                || !approvalId.equals(checkpoint.approvalId)) {
            LOGGER.info("skipping stale session approval resume, sessionId={}, approvalId={}, epoch={}",
                    sessionId, approvalId, resumeEpoch);
            return;
        }
        boolean wasLive = sessionManager.hasLocalSession(sessionId);
        var session = sessionManager.getSession(sessionId, null, approval.expectedApproverId);
        if (!wasLive) {
            restoreAgentFromCheckpoint(session.agent(), checkpoint);
        }
        if (serverA2AService != null && checkpoint.a2aTaskId != null && !checkpoint.a2aTaskId.isBlank()) {
            serverA2AService.prepareTaskForApprovalResume(checkpoint.a2aTaskId, session);
        }
        var resumeInput = AgentRunApprovalCheckpointCodec.buildResumeInput(
                checkpoint, approval, session.agent(), toolApprovalStore);
        var leaseRenewal = startLeaseRenewal(checkpoint, session);
        attachCompletionTracker(session, checkpoint, approvalId, leaseRenewal);
        if (!session.enqueueApprovalResume(resumeInput, checkpoint.sessionTurnId)) {
            if (leaseRenewal != null) leaseRenewal.cancel(false);
            toolApprovalStore.markCheckpointTerminal(ApprovalHostType.SESSION, sessionId,
                    CheckpointResumeState.FAILED, "SESSION_QUEUE_FULL", ZonedDateTime.now());
            publishTerminalError(sessionId, "Failed to enqueue approval resume: session queue full");
        }
    }

    @Override
    public void onExplicitWaitTimeoutTerminate(ToolApprovalCheckpointRecord checkpoint, ToolApprovalRecord approval) {
        var error = "APPROVAL_EXPIRED: tool approval wait timed out for tool '" + approval.toolName + "'";
        publishTerminalError(approval.hostId, error);
        if (checkpoint != null && checkpoint.a2aTaskId != null && serverA2AService != null) {
            serverA2AService.failTaskForApproval(checkpoint.a2aTaskId, error);
        }
    }

    @Override
    public void onExecutionUnknownFailClosed(ToolApprovalCheckpointRecord checkpoint, ToolApprovalRecord approval, String error) {
        publishTerminalError(approval.hostId, error);
        if (checkpoint != null && checkpoint.a2aTaskId != null && serverA2AService != null) {
            serverA2AService.failTaskForApproval(checkpoint.a2aTaskId, error);
        }
    }

    private ScheduledFuture<?> startLeaseRenewal(ToolApprovalCheckpointRecord cp, InProcessAgentSession session) {
        if (cp.resumeOwnerPod == null || cp.resumeEpoch == null || leaseScheduler.isShutdown()) return null;
        return leaseScheduler.scheduleAtFixedRate(() -> {
            if (!toolApprovalStore.renewCheckpointLease(ApprovalHostType.SESSION, cp.hostId, cp.resumeOwnerPod,
                    cp.resumeEpoch, ApprovalResumeDispatcher.CLAIM_LEASE_SECONDS)) {
                LOGGER.warn("lost session approval resume lease, cancelling turn, sessionId={}, epoch={}",
                        cp.hostId, cp.resumeEpoch);
                session.agent().cancel(CancelReason.REPLACED);
            }
        }, LEASE_RENEW_SECONDS, LEASE_RENEW_SECONDS, TimeUnit.SECONDS);
    }

    private void attachCompletionTracker(InProcessAgentSession session, ToolApprovalCheckpointRecord cp,
                                         String approvalId, ScheduledFuture<?> leaseRenewal) {
        var settled = new AtomicBoolean(false);
        var listener = new ResumeCompletionListener(session, cp.hostId, approvalId, leaseRenewal, settled, toolApprovalStore);
        session.onEvent(listener);
    }

    private void publishTerminalError(String sessionId, String message) {
        if (eventPublisher == null || sessionId == null) return;
        var err = new SseErrorEvent();
        err.message = message;
        err.detail = "TOOL_APPROVAL_TERMINATED";
        eventPublisher.publish(sessionId, err);

        var status = new SseStatusChangeEvent();
        status.status = SessionStatus.IDLE;
        eventPublisher.publish(sessionId, status);
    }

    private static final class ResumeCompletionListener implements AgentEventListener {
        private final InProcessAgentSession session;
        private final String sessionId;
        private final String approvalId;
        private final ScheduledFuture<?> leaseRenewal;
        private final AtomicBoolean settled;
        private final ToolApprovalStore store;

        ResumeCompletionListener(InProcessAgentSession session, String sessionId, String approvalId,
                                 ScheduledFuture<?> leaseRenewal, AtomicBoolean settled, ToolApprovalStore store) {
            this.session = session;
            this.sessionId = sessionId;
            this.approvalId = approvalId;
            this.leaseRenewal = leaseRenewal;
            this.settled = settled;
            this.store = store;
        }

        @Override
        public void onTurnComplete(TurnCompleteEvent event) {
            if (!settled.compareAndSet(false, true)) return;
            cleanup();
            var state = Boolean.TRUE.equals(event.cancelled)
                    ? CheckpointResumeState.CANCELLED : CheckpointResumeState.COMPLETED;
            markTerminalIfSameApproval(state, null);
        }

        @Override
        public void onError(ErrorEvent event) {
            if (!settled.compareAndSet(false, true)) return;
            cleanup();
            markTerminalIfSameApproval(CheckpointResumeState.FAILED, event.message);
        }

        @Override
        public void onToolApprovalRequest(ToolApprovalRequestEvent event) {
            if (!settled.compareAndSet(false, true)) return;
            cleanup();
        }

        private void cleanup() {
            if (leaseRenewal != null) leaseRenewal.cancel(false);
            session.removeEvent(this);
        }

        private void markTerminalIfSameApproval(CheckpointResumeState state, String error) {
            var current = store.findCheckpoint(ApprovalHostType.SESSION, sessionId).orElse(null);
            if (current != null && approvalId.equals(current.approvalId)) {
                store.markCheckpointTerminal(ApprovalHostType.SESSION, sessionId, state, error, ZonedDateTime.now());
            }
        }
    }
}
