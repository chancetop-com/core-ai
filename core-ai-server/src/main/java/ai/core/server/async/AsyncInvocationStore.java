package ai.core.server.async;

import ai.core.api.server.async.AsyncInvocationStatus;

import java.time.ZonedDateTime;
import java.util.List;
import java.util.Optional;

/**
 * Durable store for asynchronous invocations, leases, epoch fencing, and cancellation state.
 *
 * @author xander
 */
public interface AsyncInvocationStore {
    Optional<AsyncInvocation> findById(String id);

    Optional<AsyncInvocation> findByRunId(String runId);

    Optional<AsyncInvocation> findByIdempotencyKey(String businessUserId, String effectiveUserId, String requestId);

    List<AsyncInvocation> list(String businessUserId, String effectiveUserId, String correlationId,
                               AsyncInvocationStatus status, int limit);

    long count(String businessUserId, String effectiveUserId, String correlationId, AsyncInvocationStatus status);

    long countQueuedByBusiness(String businessUserId);

    long countInflightByBusiness(String businessUserId);

    long countByStates(List<AsyncInvocationStatus> statuses);

    boolean insertIfAbsent(AsyncInvocation invocation);

    List<String> findReadyBusinessIds(int limit);

    Optional<AsyncInvocation> claimNextForBusiness(String businessUserId, String ownerInstance, int leaseSeconds);

    boolean markRunning(String id, String ownerInstance, long epoch, int leaseSeconds, ZonedDateTime startedAt);

    LeaseRenewalResult renewLease(String id, String ownerInstance, long epoch, int leaseSeconds);

    boolean cancelQueued(String id, ZonedDateTime finishedAt);

    boolean requestCancelActive(String id, ZonedDateTime cancelRequestedAt);

    boolean finalizeWithEpoch(AsyncInvocation invocation);

    boolean parkForApprovalWithEpoch(String id, long epoch, String traceId, ZonedDateTime updatedAt);

    boolean requeueFromWaitingApproval(String id, long pauseSeconds, ZonedDateTime now);

    boolean cancelWaitingApproval(String id, ZonedDateTime finishedAt);

    boolean expireWaitingApproval(String id, String errorMessage, ZonedDateTime finishedAt);

    List<AsyncInvocation> findExpiredLeases(int limit);

    boolean requeueExpiredLeased(String id, long epoch);

    List<AsyncInvocation> findExpiredQueuedPastDeadline(int limit);

    boolean expireQueuedDeadline(String id, ZonedDateTime finishedAt);

    enum LeaseRenewalResult {
        RENEWED,
        CANCEL_REQUESTED,
        LOST
    }
}
