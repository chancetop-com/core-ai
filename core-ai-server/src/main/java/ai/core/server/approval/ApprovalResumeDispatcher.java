package ai.core.server.approval;

import ai.core.server.domain.RunStatus;
import ai.core.server.messaging.PodRegistry;
import ai.core.server.run.AgentRunStore;
import core.framework.db.Database;
import core.framework.inject.Inject;
import core.framework.scheduler.Job;
import core.framework.scheduler.JobContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Clock;
import java.time.ZonedDateTime;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Cross-pod durable resume dispatcher for decided tool approval checkpoints.
 * Claims READY checkpoints with joint host CAS, dispatches by host type, and reaps expired claims
 * (marking EXECUTING claims Fail-Closed as EXECUTION_UNKNOWN).
 *
 * @author Stephen
 */
public class ApprovalResumeDispatcher implements Job {
    public static final int CLAIM_LEASE_SECONDS = 60;
    public static final int MAX_RESUME_ATTEMPTS = 3;
    private static final int BATCH_LIMIT = 10;
    private static final Logger LOGGER = LoggerFactory.getLogger(ApprovalResumeDispatcher.class);

    @Inject
    public Database database;
    @Inject
    public ToolApprovalStore store;
    @Inject
    public AgentRunStore agentRunStore;
    @Inject
    public PodRegistry podRegistry;

    public Clock clock = Clock.systemUTC();
    private final Map<ApprovalHostType, ToolApprovalHostAdapter> adapters = new ConcurrentHashMap<>();
    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
    private final AtomicBoolean pollRunning = new AtomicBoolean(false);

    public void registerAdapter(ToolApprovalHostAdapter adapter) {
        adapters.put(adapter.hostType(), adapter);
    }

    public void wake() {
        executor.submit(this::pollAndDispatch);
    }

    @Override
    public void execute(JobContext context) {
        reapExpiredClaims();
        pollAndDispatch();
    }

    public void pollAndDispatch() {
        if (!pollRunning.compareAndSet(false, true)) return;
        try {
            var candidates = store.findReadyCheckpoints(BATCH_LIMIT);
            for (var key : candidates) {
                var adapter = adapters.get(key.hostType());
                if (adapter == null) continue;
                var claimed = claimWithJointCas(key);
                if (claimed.isPresent()) {
                    var bundle = claimed.get();
                    executor.submit(() -> dispatchClaimed(adapter, bundle.checkpoint(), bundle.approval()));
                }
            }
        } finally {
            pollRunning.set(false);
        }
    }

    public Optional<ClaimedResume> claimWithJointCas(ToolApprovalStore.HostKey key) {
        var now = ZonedDateTime.now(clock);
        var ownerPod = podRegistry != null ? podRegistry.podId() : "local";
        if (database == null) {
            return doClaim(key, ownerPod, now);
        }
        try (var tx = database.beginTransaction()) {
            var result = doClaim(key, ownerPod, now);
            if (result.isPresent()) {
                tx.commit();
            } else {
                tx.rollback();
            }
            return result;
        }
    }

    public void reapExpiredClaims() {
        var now = ZonedDateTime.now(clock);
        var expired = store.findExpiredClaimedCheckpoints(now, BATCH_LIMIT);
        for (var checkpoint : expired) {
            reapSingleExpiredClaim(checkpoint, now);
        }
    }

    public void shutdown() {
        executor.shutdownNow();
    }

    private Optional<ClaimedResume> doClaim(ToolApprovalStore.HostKey key, String ownerPod, ZonedDateTime now) {
        var checkpoint = store.findCheckpoint(key.hostType(), key.hostId()).orElse(null);
        if (checkpoint == null || checkpoint.resumeState != CheckpointResumeState.READY) return Optional.empty();
        var approval = store.findApproval(checkpoint.approvalId).orElse(null);
        if (approval == null) return Optional.empty();
        if (approval.status != ToolApprovalStatus.APPROVED && approval.status != ToolApprovalStatus.REJECTED) {
            return Optional.empty();
        }
        if (approval.status == ToolApprovalStatus.APPROVED && approval.executionState != ToolExecutionState.NOT_STARTED) {
            return Optional.empty();
        }
        if (agentRunStore != null && key.hostType() == ApprovalHostType.AGENT_RUN
                && !agentRunStore.claimRunningFromWaiting(key.hostId())) {
            return Optional.empty();
        }
        var claimed = store.claimReadyCheckpoint(key.hostType(), key.hostId(), ownerPod, CLAIM_LEASE_SECONDS, now);
        return claimed.map(cp -> new ClaimedResume(cp, approval));
    }

    private void dispatchClaimed(ToolApprovalHostAdapter adapter, ToolApprovalCheckpointRecord checkpoint, ToolApprovalRecord approval) {
        try {
            adapter.resume(checkpoint, approval);
        } catch (RuntimeException e) {
            LOGGER.error("approval resume failed, hostType={}, hostId={}, approvalId={}",
                    checkpoint.hostType, checkpoint.hostId, approval.approvalId, e);
        }
    }

    private void reapSingleExpiredClaim(ToolApprovalCheckpointRecord cp, ZonedDateTime now) {
        var approval = store.findApproval(cp.approvalId).orElse(null);
        if (approval == null) return;
        var adapter = adapters.get(cp.hostType);
        if (approval.executionState == ToolExecutionState.EXECUTING) {
            String err = "EXECUTION_UNKNOWN: worker lease expired while approved tool call was executing";
            runInTransaction(() -> {
                store.markExecutionUnknown(approval.approvalId, err, now);
                store.markExpiredClaimFailed(cp.hostType, cp.hostId, cp.resumeEpoch, err, now);
            });
            if (adapter != null) adapter.onExecutionUnknownFailClosed(cp, approval, err);
            LOGGER.error("fail-closed EXECUTION_UNKNOWN after expired resume lease, hostType={}, hostId={}, approvalId={}",
                    cp.hostType, cp.hostId, approval.approvalId);
            return;
        }
        if (approval.executionState == ToolExecutionState.EXECUTED) {
            String err = "EXECUTION_POST_COMMIT_CRASH: worker lease expired after approved tool call executed";
            runInTransaction(() -> store.markExpiredClaimFailed(cp.hostType, cp.hostId, cp.resumeEpoch, err, now));
            if (adapter != null) adapter.onExecutionUnknownFailClosed(cp, approval, err);
            return;
        }
        int attempts = cp.resumeAttempts != null ? cp.resumeAttempts : 0;
        if (attempts >= MAX_RESUME_ATTEMPTS) {
            String err = "MAX_RESUME_ATTEMPTS_EXCEEDED: exceeded " + MAX_RESUME_ATTEMPTS + " resume attempts";
            runInTransaction(() -> store.markExpiredClaimFailed(cp.hostType, cp.hostId, cp.resumeEpoch, err, now));
            if (adapter != null) adapter.onExecutionUnknownFailClosed(cp, approval, err);
            return;
        }
        runInTransaction(() -> {
            if (cp.hostType == ApprovalHostType.AGENT_RUN && agentRunStore != null) {
                var run = agentRunStore.get(cp.hostId).orElse(null);
                if (run != null && run.status == RunStatus.RUNNING) {
                    agentRunStore.markWaitingApproval(cp.hostId);
                }
            }
            store.releaseExpiredClaimToReady(cp.hostType, cp.hostId, cp.resumeEpoch, "lease expired before tool execution", now);
        });
    }

    private void runInTransaction(Runnable work) {
        if (database == null) {
            work.run();
            return;
        }
        try (var tx = database.beginTransaction()) {
            work.run();
            tx.commit();
        }
    }

    public record ClaimedResume(ToolApprovalCheckpointRecord checkpoint, ToolApprovalRecord approval) {
    }
}
