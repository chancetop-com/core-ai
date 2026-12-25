package ai.core.server.approval;

import ai.core.server.async.AsyncInvocationStore;
import core.framework.db.Database;
import core.framework.inject.Inject;
import core.framework.scheduler.Job;
import core.framework.scheduler.JobContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Clock;
import java.time.Duration;
import java.time.ZonedDateTime;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Expires ONLY pending approvals that explicitly configured {@code wait_expires_at}.
 * Approvals with {@code wait_expires_at == NULL} never expire automatically (long-running task invariant).
 *
 * @author Stephen
 */
public class ToolApprovalExpiryJob implements Job {
    private static final int BATCH_LIMIT = 50;
    private static final Logger LOGGER = LoggerFactory.getLogger(ToolApprovalExpiryJob.class);

    @Inject
    public Database database;
    @Inject
    public ToolApprovalStore store;

    public Clock clock = Clock.systemUTC();
    private final Map<ApprovalHostType, ToolApprovalHostAdapter> adapters = new ConcurrentHashMap<>();
    private volatile AsyncInvocationStore asyncInvocationStore;
    private volatile Runnable resumeWakeCallback;
    private volatile Runnable asyncPollerWakeCallback;

    public void registerAdapter(ToolApprovalHostAdapter adapter) {
        adapters.put(adapter.hostType(), adapter);
    }

    public void setAsyncInvocationStore(AsyncInvocationStore asyncInvocationStore) {
        this.asyncInvocationStore = asyncInvocationStore;
    }

    public void setResumeWakeCallback(Runnable resumeWakeCallback) {
        this.resumeWakeCallback = resumeWakeCallback;
    }

    public void setAsyncPollerWakeCallback(Runnable asyncPollerWakeCallback) {
        this.asyncPollerWakeCallback = asyncPollerWakeCallback;
    }

    @Override
    public void execute(JobContext context) {
        processExpired();
    }

    public int processExpired() {
        var now = ZonedDateTime.now(clock);
        var expired = store.findExpiredPendingApprovals(now, BATCH_LIMIT);
        int processed = 0;
        for (var approval : expired) {
            if (expireOne(approval, now)) processed++;
        }
        return processed;
    }

    private boolean expireOne(ToolApprovalRecord approval, ZonedDateTime now) {
        var action = approval.onWaitTimeout != null ? approval.onWaitTimeout : ApprovalWaitTimeoutAction.TERMINATE_TIMEOUT;
        var checkpointRef = new ToolApprovalCheckpointRecord[1];
        var expiredOk = new boolean[]{false};
        runInTransaction(() -> {
            if (!store.expirePending(approval.approvalId, now)) return;
            store.revokeAllActiveTokens(approval.approvalId, now);
            var cp = store.findCheckpoint(approval.hostType, approval.hostId).orElse(null);
            checkpointRef[0] = cp;
            if (action == ApprovalWaitTimeoutAction.REJECT_AND_CONTINUE) {
                if (approval.invocationId != null && asyncInvocationStore != null) {
                    long pauseSeconds = cp != null && cp.pausedAt != null
                            ? Math.max(0L, Duration.between(cp.pausedAt, now).getSeconds()) : 0L;
                    asyncInvocationStore.requeueFromWaitingApproval(approval.invocationId, pauseSeconds, now);
                } else {
                    store.markCheckpointReady(approval.hostType, approval.hostId, approval.approvalId, now);
                }
            } else {
                store.markCheckpointTerminal(approval.hostType, approval.hostId, CheckpointResumeState.CANCELLED,
                        "approval wait timeout expired", now);
            }
            expiredOk[0] = true;
        });
        if (!expiredOk[0]) return false;

        LOGGER.info("explicit tool approval wait expired, approvalId={}, hostType={}, hostId={}, action={}",
                approval.approvalId, approval.hostType, approval.hostId, action);
        if (action == ApprovalWaitTimeoutAction.REJECT_AND_CONTINUE) {
            if (approval.invocationId != null && asyncPollerWakeCallback != null) asyncPollerWakeCallback.run();
            else if (resumeWakeCallback != null) resumeWakeCallback.run();
        } else {
            var adapter = adapters.get(approval.hostType);
            if (adapter != null) adapter.onExplicitWaitTimeoutTerminate(checkpointRef[0], approval);
        }
        return true;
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
}
