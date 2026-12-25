package ai.core.server.async;

import ai.core.agent.CancelReason;
import ai.core.api.server.async.AsyncAttachmentRef;
import ai.core.api.server.async.AsyncInvocationStatus;
import ai.core.api.server.run.LLMCallRequest;
import ai.core.server.approval.ToolApprovalService;
import ai.core.server.approval.ToolApprovalStore;
import ai.core.server.domain.AgentRun;
import ai.core.server.domain.RunStatus;
import ai.core.server.domain.TriggerType;
import ai.core.server.event.AgentRunLifecycleTransitions;
import ai.core.server.file.FileService;
import ai.core.server.messaging.PodRegistry;
import ai.core.server.run.AgentRunExecutionCore;
import ai.core.server.run.AgentRunStore;
import ai.core.utils.JsonUtil;
import core.framework.inject.Inject;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Multi-pod PostgreSQL worker that claims queued asynchronous invocations fairly across businesses
 * using {@code FOR UPDATE SKIP LOCKED}, renews leases every 15 seconds, executes through
 * {@link AgentRunExecutionCore}, and finalizes via {@link AsyncInvocationFinalizer}.
 *
 * @author xander
 */
public class AsyncInvocationWorker {
    public static final int DEFAULT_CONCURRENCY = 10;
    static final int LEASE_SECONDS = 60;
    static final int LEASE_RENEW_SECONDS = 15;
    private static final long POLL_INTERVAL_MILLIS = 250;
    private static final int MAX_READY_BUSINESSES = 50;
    private static final Logger LOGGER = LoggerFactory.getLogger(AsyncInvocationWorker.class);

    private static List<String> rotateBusinesses(List<String> businesses, String lastBusinessId) {
        if (businesses.size() <= 1 || lastBusinessId == null) return businesses;
        int startIndex = 0;
        for (int i = 0; i < businesses.size(); i++) {
            if (businesses.get(i).compareTo(lastBusinessId) > 0) {
                startIndex = i;
                break;
            }
        }
        if (startIndex == 0) return businesses;
        var rotated = new ArrayList<String>(businesses.size());
        rotated.addAll(businesses.subList(startIndex, businesses.size()));
        rotated.addAll(businesses.subList(0, startIndex));
        return rotated;
    }

    private static AsyncInvocationFinalizer.FinalizationData toFinalizationData(AgentRunExecutionCore.ExecutionOutcome outcome) {
        var status = switch (outcome.status()) {
            case SUCCEEDED -> AsyncInvocationStatus.SUCCEEDED;
            case WAITING_APPROVAL -> AsyncInvocationStatus.WAITING_APPROVAL;
            case TIMED_OUT -> AsyncInvocationStatus.TIMED_OUT;
            case CANCELLED -> AsyncInvocationStatus.CANCELLED;
            case FAILED -> AsyncInvocationStatus.FAILED;
        };
        return new AsyncInvocationFinalizer.FinalizationData(
                status, outcome.output(), outcome.errorCode(), outcome.errorMessage(),
                outcome.retryable(), false, outcome.errorStack(),
                outcome.tokenUsage(), outcome.transcript(), outcome.traceId(), ZonedDateTime.now());
    }

    private final int maxConcurrency;
    private final Semaphore slots;
    private final ExecutorService executor;
    private final ScheduledExecutorService leaseScheduler;
    private final Map<String, AsyncInvocation> activeInvocations = new ConcurrentHashMap<>();
    private final Set<String> cancelledIds = ConcurrentHashMap.newKeySet();
    private final Semaphore wakeSignal = new Semaphore(0);
    private volatile boolean running;
    private volatile String lastBusinessId;
    private Thread pollerThread;

    @Inject
    AsyncInvocationStore invocationStore;
    @Inject
    AsyncKafkaControlStore kafkaControlStore;
    @Inject
    AgentRunStore agentRunStore;
    @Inject
    AgentRunLifecycleTransitions lifecycleTransitions;
    @Inject
    AgentRunExecutionCore executionCore;
    @Inject
    AsyncInvocationFinalizer finalizer;
    @Inject
    FileService fileService;
    @Inject
    PodRegistry podRegistry;

    private volatile ToolApprovalService toolApprovalService;
    private volatile ToolApprovalStore toolApprovalStore;

    public AsyncInvocationWorker() {
        this.maxConcurrency = DEFAULT_CONCURRENCY;
        this.slots = new Semaphore(this.maxConcurrency);
        this.executor = Executors.newFixedThreadPool(this.maxConcurrency);
        this.leaseScheduler = Executors.newScheduledThreadPool(1);
    }

    public void start() {
        if (running) return;
        running = true;
        pollerThread = Thread.ofVirtual().name("async-invocation-poller").start(this::pollLoop);
        LOGGER.info("async invocation worker started, concurrency={}, pod={}", maxConcurrency, podId());
    }

    public void stop() {
        running = false;
        wakePoller();
        if (pollerThread != null) {
            pollerThread.interrupt();
        }
        executor.shutdown();
        try {
            if (!executor.awaitTermination(30, TimeUnit.SECONDS)) {
                executor.shutdownNow();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            executor.shutdownNow();
        }
        leaseScheduler.shutdown();
        try {
            if (!leaseScheduler.awaitTermination(10, TimeUnit.SECONDS)) {
                leaseScheduler.shutdownNow();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            leaseScheduler.shutdownNow();
        }
        LOGGER.info("async invocation worker stopped, pod={}", podId());
    }

    public void wakePoller() {
        if (wakeSignal.availablePermits() == 0) {
            wakeSignal.release();
        }
    }

    public boolean cancelLocal(String invocationId) {
        if (invocationId == null || invocationId.isBlank()) return false;
        cancelledIds.add(invocationId);
        var active = activeInvocations.get(invocationId);
        if (active == null) return false;
        if (active.runId != null) {
            executionCore.cancelLocal(active.runId, CancelReason.USER_CANCELLED);
        }
        return true;
    }

    public int activeCount() {
        return activeInvocations.size();
    }

    public void setToolApproval(ToolApprovalService approvalService, ToolApprovalStore approvalStore) {
        this.toolApprovalService = approvalService;
        this.toolApprovalStore = approvalStore;
    }

    boolean pollOnce() {
        if (!slots.tryAcquire()) return false;
        var claimed = claimFairly();
        if (claimed == null) {
            slots.release();
            return false;
        }
        try {
            executor.submit(() -> runWithPermit(claimed));
            return true;
        } catch (RuntimeException e) {
            slots.release();
            LOGGER.warn("failed to dispatch claimed invocation, invocationId={}", claimed.id, e);
            return false;
        }
    }

    void executeClaimed(AsyncInvocation invocation) {
        activeInvocations.put(invocation.id, invocation);
        var leaseLost = new AtomicBoolean(false);
        ScheduledFuture<?> renewFuture = null;
        try {
            if (cancelledIds.remove(invocation.id)) {
                finalizeCancelled(invocation);
                return;
            }
            var payload = parseDispatchPayload(invocation);
            if (payload == null) return;

            var startedAt = ZonedDateTime.now();
            if (!transitionToRunning(invocation, startedAt)) return;

            renewFuture = startLeaseRenewal(invocation, leaseLost);
            var attachments = resolveAttachments(payload.attachments, invocation);
            var runEntity = loadOrCreateRunEntity(invocation, payload, startedAt);
            var resumeCtx = AsyncWorkerApprovalHelper.findResumable(invocation.runId, toolApprovalStore);
            var outcome = AsyncWorkerApprovalHelper.executeOrResume(new AsyncWorkerApprovalHelper.ExecuteParams(
                    executionCore, runEntity, payload, attachments, resumeCtx, toolApprovalStore,
                    () -> cancelledIds.contains(invocation.id) || leaseLost.get()));
            if (leaseLost.get()) {
                LOGGER.warn("dropping outcome after lease lost, invocationId={}, epoch={}", invocation.id, invocation.epoch);
                return;
            }
            if (outcome.status() == AgentRunExecutionCore.Status.WAITING_APPROVAL) {
                AsyncWorkerApprovalHelper.parkInvocation(new AsyncWorkerApprovalHelper.ParkParams(
                        invocation, runEntity, payload, attachments, outcome, resumeCtx, finalizer, toolApprovalService));
                return;
            }
            AsyncWorkerApprovalHelper.markResumedCheckpointTerminal(resumeCtx, outcome, toolApprovalStore);
            finalizer.finalizeWithEpoch(invocation, toFinalizationData(outcome));
        } catch (Exception e) {
            LOGGER.error("unexpected error executing async invocation, invocationId={}", invocation.id, e);
            if (!leaseLost.get()) {
                finalizeUnexpectedError(invocation, e);
            }
        } finally {
            if (renewFuture != null) renewFuture.cancel(false);
            activeInvocations.remove(invocation.id);
            cancelledIds.remove(invocation.id);
        }
    }

    private void pollLoop() {
        while (running) {
            try {
                if (pollOnce()) continue;
                waitBeforeNextPoll();
            } catch (Exception e) {
                LOGGER.warn("async invocation poll cycle failed", e);
                waitBeforeNextPoll();
            }
        }
    }

    private void waitBeforeNextPoll() {
        try {
            wakeSignal.tryAcquire(POLL_INTERVAL_MILLIS, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private AsyncInvocation claimFairly() {
        var readyBusinesses = invocationStore.findReadyBusinessIds(MAX_READY_BUSINESSES);
        if (readyBusinesses.isEmpty()) return null;
        var control = kafkaControlStore.get();
        int maxInflight = control.maxInflightPerBiz();
        for (var businessId : rotateBusinesses(readyBusinesses, lastBusinessId)) {
            if (invocationStore.countInflightByBusiness(businessId) >= maxInflight) continue;
            var claimed = invocationStore.claimNextForBusiness(businessId, podId(), LEASE_SECONDS);
            if (claimed.isPresent()) {
                lastBusinessId = businessId;
                return claimed.get();
            }
        }
        return null;
    }

    private void runWithPermit(AsyncInvocation invocation) {
        try {
            executeClaimed(invocation);
        } finally {
            slots.release();
            wakePoller();
        }
    }

    private AsyncDispatchPayload parseDispatchPayload(AsyncInvocation invocation) {
        if (invocation.dispatchPayload == null || invocation.dispatchPayload.isBlank()) {
            finalizeFailed(invocation, "missing dispatch payload");
            return null;
        }
        try {
            var payload = JsonUtil.fromJson(AsyncDispatchPayload.class, invocation.dispatchPayload);
            if (payload == null || payload.definition == null) {
                finalizeFailed(invocation, "invalid dispatch payload");
                return null;
            }
            return payload;
        } catch (RuntimeException e) {
            finalizeFailed(invocation, "failed to deserialize dispatch payload: " + e.getMessage());
            return null;
        }
    }

    private boolean transitionToRunning(AsyncInvocation invocation, ZonedDateTime startedAt) {
        if (invocationStore.markRunning(invocation.id, podId(), invocation.epoch, LEASE_SECONDS, startedAt)) {
            invocation.state = AsyncInvocationStatus.RUNNING;
            invocation.stateVersion = (invocation.stateVersion != null ? invocation.stateVersion : 1) + 1;
            invocation.executionStartedAt = startedAt;
            if (invocation.runId != null) {
                transitionRunToRunning(invocation.runId, startedAt);
            }
            return true;
        }
        var latest = invocationStore.findById(invocation.id).orElse(null);
        if (latest != null && latest.state == AsyncInvocationStatus.CANCEL_REQUESTED
                && Objects.equals(latest.epoch, invocation.epoch)) {
            finalizeCancelled(latest);
        }
        return false;
    }

    private void transitionRunToRunning(String runId, ZonedDateTime startedAt) {
        var transitions = lifecycleTransitions != null
                ? lifecycleTransitions : AgentRunLifecycleTransitions.withoutEvents(agentRunStore);
        if (!transitions.markRunningInTransaction(runId, startedAt)) {
            agentRunStore.claimRunningFromWaiting(runId);
        }
    }

    private ScheduledFuture<?> startLeaseRenewal(AsyncInvocation invocation, AtomicBoolean leaseLost) {
        return leaseScheduler.scheduleAtFixedRate(() -> {
            try {
                var result = invocationStore.renewLease(invocation.id, podId(), invocation.epoch, LEASE_SECONDS);
                if (result == AsyncInvocationStore.LeaseRenewalResult.CANCEL_REQUESTED) {
                    cancelledIds.add(invocation.id);
                    if (invocation.runId != null) {
                        executionCore.cancelLocal(invocation.runId, CancelReason.USER_CANCELLED);
                    }
                } else if (result == AsyncInvocationStore.LeaseRenewalResult.LOST) {
                    leaseLost.set(true);
                    if (invocation.runId != null) {
                        executionCore.cancelLocal(invocation.runId, CancelReason.USER_CANCELLED);
                    }
                }
            } catch (RuntimeException e) {
                LOGGER.warn("failed to renew async invocation lease, invocationId={}", invocation.id, e);
            }
        }, LEASE_RENEW_SECONDS, LEASE_RENEW_SECONDS, TimeUnit.SECONDS);
    }

    private List<LLMCallRequest.Attachment> resolveAttachments(List<AsyncAttachmentRef> refs, AsyncInvocation invocation) {
        if (refs == null || refs.isEmpty()) return null;
        var resolved = new ArrayList<LLMCallRequest.Attachment>(refs.size());
        for (var ref : refs) {
            var attachment = new LLMCallRequest.Attachment();
            attachment.type = ref.type;
            if (ref.fileId != null && !ref.fileId.isBlank()) {
                var record = fileService.get(ref.fileId.trim());
                if (!Objects.equals(record.userId, invocation.effectiveUserId)
                        && !Objects.equals(record.userId, invocation.businessUserId)) {
                    throw new IllegalStateException("attachment file access denied, fileId=" + ref.fileId);
                }
                attachment.data = Base64.getEncoder().encodeToString(fileService.getBytes(record));
                attachment.mediaType = ref.mediaType != null && !ref.mediaType.isBlank()
                        ? ref.mediaType
                        : record.contentType;
            } else {
                attachment.url = ref.url;
                attachment.data = ref.data;
                attachment.mediaType = ref.mediaType;
            }
            resolved.add(attachment);
        }
        return resolved;
    }

    private AgentRun loadOrCreateRunEntity(AsyncInvocation invocation, AsyncDispatchPayload payload, ZonedDateTime startedAt) {
        var existing = invocation.runId != null ? agentRunStore.get(invocation.runId).orElse(null) : null;
        if (existing != null) {
            existing.status = RunStatus.RUNNING;
            existing.startedAt = startedAt;
            return existing;
        }
        var run = new AgentRun();
        run.id = invocation.runId;
        run.agentId = invocation.targetId;
        run.userId = invocation.effectiveUserId;
        run.triggeredBy = TriggerType.API;
        run.status = RunStatus.RUNNING;
        run.input = payload.input;
        run.startedAt = startedAt;
        return run;
    }

    private void finalizeCancelled(AsyncInvocation invocation) {
        var data = new AsyncInvocationFinalizer.FinalizationData(
                AsyncInvocationStatus.CANCELLED, null, AsyncErrorCodes.CANCELLED, "execution cancelled",
                Boolean.FALSE, false, null, null, null, invocation.traceId, ZonedDateTime.now());
        finalizer.finalizeWithEpoch(invocation, data);
    }

    private void finalizeFailed(AsyncInvocation invocation, String message) {
        var data = new AsyncInvocationFinalizer.FinalizationData(
                AsyncInvocationStatus.FAILED, null, AsyncErrorCodes.EXECUTION_FAILED, message,
                Boolean.FALSE, false, null, null, null, invocation.traceId, ZonedDateTime.now());
        finalizer.finalizeWithEpoch(invocation, data);
    }

    private void finalizeUnexpectedError(AsyncInvocation invocation, Exception error) {
        var message = error.getMessage() != null ? error.getMessage() : error.toString();
        finalizeFailed(invocation, message);
    }

    private String podId() {
        return podRegistry != null ? podRegistry.podId() : "local";
    }
}
