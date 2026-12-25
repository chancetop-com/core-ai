package ai.core.server.async;

import ai.core.api.server.async.AsyncInvocationStatus;
import ai.core.api.server.async.AsyncNotifyMode;
import ai.core.server.approval.ApprovalHostType;
import ai.core.server.approval.ToolApprovalCheckpointRecord;
import ai.core.server.approval.ToolApprovalRecord;
import ai.core.server.approval.ToolApprovalService;
import ai.core.server.domain.AgentRun;
import ai.core.server.domain.RunStatus;
import ai.core.server.domain.TokenUsage;
import ai.core.server.domain.TranscriptEntry;
import ai.core.server.event.AgentRunLifecycleTransitions;
import ai.core.server.file.FileService;
import ai.core.server.run.AgentRunStore;
import ai.core.utils.JsonUtil;
import core.framework.inject.Inject;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Single transactional gateway (T2) that finalizes an asynchronous invocation with epoch fencing,
 * synchronizes its {@code app.agent_runs} projection, spills oversized outputs to object storage,
 * and inserts the matching outbox event in the same database transaction.
 *
 * @author xander
 */
public class AsyncInvocationFinalizer {
    public static final int MAX_INLINE_OUTPUT_BYTES = 128 * 1024;
    private static final Logger LOGGER = LoggerFactory.getLogger(AsyncInvocationFinalizer.class);

    static String truncateUtf8(String text, int maxBytes) {
        if (text == null) return null;
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        if (bytes.length <= maxBytes) return text;
        int end = maxBytes;
        while (end > 0 && (bytes[end] & 0xC0) == 0x80) {
            end--;
        }
        return new String(bytes, 0, end, StandardCharsets.UTF_8);
    }

    private static RunStatus toRunStatus(AsyncInvocationStatus status) {
        return switch (status) {
            case SUCCEEDED -> RunStatus.COMPLETED;
            case WAITING_APPROVAL -> RunStatus.WAITING_APPROVAL;
            case TIMED_OUT -> RunStatus.TIMEOUT;
            case CANCELLED -> RunStatus.CANCELLED;
            case FAILED, UNKNOWN, REJECTED -> RunStatus.FAILED;
            default -> RunStatus.RUNNING;
        };
    }

    @Inject
    AsyncInvocationStore invocationStore;
    @Inject
    AsyncOutboxStore outboxStore;
    @Inject
    AgentRunStore agentRunStore;
    @Inject
    AgentRunLifecycleTransitions lifecycleTransitions;
    @Inject
    AsyncTransactionRunner transactionRunner;
    @Inject
    FileService fileService;
    private volatile Runnable outboxWakeCallback;

    public void setOutboxWakeCallback(Runnable outboxWakeCallback) {
        this.outboxWakeCallback = outboxWakeCallback;
    }

    public boolean finalizeWithEpoch(AsyncInvocation invocation, FinalizationData data) {
        var finishedAt = data.finishedAt() != null ? data.finishedAt() : ZonedDateTime.now();
        var latestRun = invocation.runId != null ? agentRunStore.get(invocation.runId).orElse(null) : null;
        var fullOutput = data.output();
        applyOutputWithSpill(invocation, fullOutput);
        invocation.state = data.status();
        invocation.finishedAt = finishedAt;
        invocation.errorCode = data.errorCode();
        invocation.errorMessage = data.errorMessage();
        invocation.retryable = data.retryable();
        invocation.effectsMayHaveOccurred = data.effectsMayHaveOccurred();
        if (data.traceId() != null && !data.traceId().isBlank()) {
            invocation.traceId = data.traceId();
        } else if (latestRun != null && latestRun.traceId != null && !latestRun.traceId.isBlank()) {
            invocation.traceId = latestRun.traceId;
        }
        if (data.tokenUsage() != null) {
            invocation.tokenInput = data.tokenUsage().input;
            invocation.tokenOutput = data.tokenUsage().output;
        }
        if (latestRun != null && latestRun.artifacts != null && !latestRun.artifacts.isEmpty()) {
            var refs = AsyncViewMapper.toArtifactRefs(latestRun.artifacts);
            invocation.artifactsJson = refs != null ? JsonUtil.toJson(refs) : null;
        }
        int nextStateVersion = (invocation.stateVersion != null ? invocation.stateVersion : 1) + 1;

        var finalized = new AtomicBoolean(false);
        transactionRunner.runInTransaction(() -> {
            if (!invocationStore.finalizeWithEpoch(invocation)) return;
            invocation.stateVersion = nextStateVersion;
            invocation.ownerInstance = null;
            invocation.leaseUntil = null;
            invocation.dispatchPayload = null;
            syncAgentRun(latestRun, invocation, fullOutput, data.errorStack(), data.transcript(), finishedAt);
            enqueueOutboxIfRequested(invocation, nextStateVersion, finishedAt);
            finalized.set(true);
        });
        return finalized.get();
    }

    public boolean finalizeQueuedCancel(AsyncInvocation invocation, ZonedDateTime finishedAt) {
        var finalized = new AtomicBoolean(false);
        int nextStateVersion = (invocation.stateVersion != null ? invocation.stateVersion : 1) + 1;
        transactionRunner.runInTransaction(() -> {
            if (!invocationStore.cancelQueued(invocation.id, finishedAt)) return;
            invocation.state = AsyncInvocationStatus.CANCELLED;
            invocation.stateVersion = nextStateVersion;
            invocation.cancelRequestedAt = finishedAt;
            invocation.finishedAt = finishedAt;
            invocation.errorCode = AsyncErrorCodes.CANCELLED;
            invocation.errorMessage = "cancelled before execution started";
            invocation.retryable = Boolean.FALSE;
            invocation.dispatchPayload = null;
            if (invocation.runId != null) {
                transitions().cancel(invocation.runId, finishedAt);
            }
            enqueueOutboxIfRequested(invocation, nextStateVersion, finishedAt);
            finalized.set(true);
        });
        return finalized.get();
    }

    public boolean parkForApprovalWithEpoch(AsyncInvocation invocation, ToolApprovalRecord approval,
                                            ToolApprovalCheckpointRecord checkpoint, AgentRun runEntity,
                                            String approvalPageUrl, ToolApprovalService approvalService) {
        var now = approval.createdAt != null ? approval.createdAt : ZonedDateTime.now();
        int nextStateVersion = (invocation.stateVersion != null ? invocation.stateVersion : 1) + 1;
        var parked = new AtomicBoolean(false);
        transactionRunner.runInTransaction(() -> {
            if (!invocationStore.parkForApprovalWithEpoch(invocation.id, invocation.epoch, invocation.traceId, now)) return;
            invocation.state = AsyncInvocationStatus.WAITING_APPROVAL;
            invocation.stateVersion = nextStateVersion;
            invocation.ownerInstance = null;
            invocation.leaseUntil = null;
            if (runEntity != null) {
                transitions().parkForApproval(runEntity, approval, checkpoint, approvalPageUrl, approvalService);
            } else if (approvalService != null) {
                approvalService.parkInCurrentTransaction(approval, checkpoint);
            }
            enqueueApprovalOutboxIfRequested(invocation, approval, approvalPageUrl, nextStateVersion, now);
            parked.set(true);
        });
        return parked.get();
    }

    public boolean finalizeWaitingApprovalCancel(AsyncInvocation invocation, ZonedDateTime finishedAt,
                                                 ToolApprovalService approvalService) {
        var finalized = new AtomicBoolean(false);
        int nextStateVersion = (invocation.stateVersion != null ? invocation.stateVersion : 1) + 1;
        transactionRunner.runInTransaction(() -> {
            if (!invocationStore.cancelWaitingApproval(invocation.id, finishedAt)) return;
            invocation.state = AsyncInvocationStatus.CANCELLED;
            invocation.stateVersion = nextStateVersion;
            invocation.cancelRequestedAt = finishedAt;
            invocation.finishedAt = finishedAt;
            invocation.errorCode = AsyncErrorCodes.CANCELLED;
            invocation.errorMessage = "cancelled while waiting for tool approval";
            invocation.retryable = Boolean.FALSE;
            invocation.dispatchPayload = null;
            if (invocation.runId != null) {
                transitions().cancel(invocation.runId, finishedAt);
                if (approvalService != null) {
                    approvalService.cancelPendingInCurrentTransaction(ApprovalHostType.AGENT_RUN, invocation.runId,
                            "async invocation cancelled", finishedAt);
                }
            }
            enqueueOutboxIfRequested(invocation, nextStateVersion, finishedAt);
            finalized.set(true);
        });
        return finalized.get();
    }

    public boolean finalizeWaitingApprovalExpired(AsyncInvocation invocation, String errorMessage, ZonedDateTime finishedAt) {
        var finalized = new AtomicBoolean(false);
        int nextStateVersion = (invocation.stateVersion != null ? invocation.stateVersion : 1) + 1;
        transactionRunner.runInTransaction(() -> {
            if (!invocationStore.expireWaitingApproval(invocation.id, errorMessage, finishedAt)) return;
            invocation.state = AsyncInvocationStatus.TIMED_OUT;
            invocation.stateVersion = nextStateVersion;
            invocation.finishedAt = finishedAt;
            invocation.errorCode = AsyncErrorCodes.DEADLINE_EXCEEDED;
            invocation.errorMessage = errorMessage;
            invocation.retryable = Boolean.FALSE;
            invocation.dispatchPayload = null;
            if (invocation.runId != null) {
                transitions().expireWaitingApproval(invocation.runId, errorMessage, finishedAt);
            }
            enqueueOutboxIfRequested(invocation, nextStateVersion, finishedAt);
            finalized.set(true);
        });
        return finalized.get();
    }

    public boolean finalizeQueuedDeadlineExpired(AsyncInvocation invocation, ZonedDateTime finishedAt) {
        var finalized = new AtomicBoolean(false);
        int nextStateVersion = (invocation.stateVersion != null ? invocation.stateVersion : 1) + 1;
        transactionRunner.runInTransaction(() -> {
            if (!invocationStore.expireQueuedDeadline(invocation.id, finishedAt)) return;
            invocation.state = AsyncInvocationStatus.TIMED_OUT;
            invocation.stateVersion = nextStateVersion;
            invocation.finishedAt = finishedAt;
            invocation.errorCode = AsyncErrorCodes.DEADLINE_EXCEEDED;
            invocation.errorMessage = "invocation deadline exceeded while queued";
            invocation.retryable = Boolean.TRUE;
            invocation.dispatchPayload = null;
            if (invocation.runId != null) {
                transitions().failInterrupted(invocation.runId, invocation.errorMessage, finishedAt);
            }
            enqueueOutboxIfRequested(invocation, nextStateVersion, finishedAt);
            finalized.set(true);
        });
        return finalized.get();
    }

    private void applyOutputWithSpill(AsyncInvocation invocation, String fullOutput) {
        if (fullOutput == null) {
            invocation.output = null;
            invocation.outputFileId = null;
            invocation.outputTruncated = Boolean.FALSE;
            return;
        }
        byte[] utf8 = fullOutput.getBytes(StandardCharsets.UTF_8);
        if (utf8.length <= MAX_INLINE_OUTPUT_BYTES) {
            invocation.output = fullOutput;
            invocation.outputFileId = null;
            invocation.outputTruncated = Boolean.FALSE;
            return;
        }
        invocation.output = truncateUtf8(fullOutput, MAX_INLINE_OUTPUT_BYTES);
        invocation.outputTruncated = Boolean.TRUE;
        invocation.outputFileId = spillOutputToFile(invocation, utf8);
    }

    private String spillOutputToFile(AsyncInvocation invocation, byte[] utf8) {
        if (fileService == null) return null;
        try {
            var temp = Files.createTempFile("async-output-", ".txt");
            Files.write(temp, utf8);
            var fileName = "async-output-" + (invocation.runId != null ? invocation.runId : invocation.id) + ".txt";
            return fileService.upload(invocation.effectiveUserId, fileName, "text/plain", temp, false).id;
        } catch (IOException | RuntimeException e) {
            LOGGER.warn("failed to spill oversized async output to file storage, invocationId={}", invocation.id, e);
            return null;
        }
    }

    private void syncAgentRun(AgentRun existingRun, AsyncInvocation invocation, String fullOutput, String errorStack,
                              List<TranscriptEntry> transcript, ZonedDateTime finishedAt) {
        if (existingRun == null) return;
        existingRun.status = toRunStatus(invocation.state);
        existingRun.output = fullOutput;
        existingRun.error = invocation.errorMessage;
        existingRun.errorStack = errorStack;
        existingRun.completedAt = finishedAt;
        if (invocation.traceId != null && !invocation.traceId.isBlank()) {
            existingRun.traceId = invocation.traceId;
        }
        if (invocation.tokenInput != null || invocation.tokenOutput != null) {
            var usage = new TokenUsage();
            usage.input = invocation.tokenInput != null ? invocation.tokenInput : 0L;
            usage.output = invocation.tokenOutput != null ? invocation.tokenOutput : 0L;
            existingRun.tokenUsage = usage;
        }
        if (transcript != null) {
            existingRun.transcript = transcript;
        }
        transitions().finish(existingRun);
    }

    private AgentRunLifecycleTransitions transitions() {
        return lifecycleTransitions != null ? lifecycleTransitions : AgentRunLifecycleTransitions.withoutEvents(agentRunStore);
    }

    private void enqueueApprovalOutboxIfRequested(AsyncInvocation invocation, ToolApprovalRecord approval,
                                                  String approvalPageUrl, int stateVersion, ZonedDateTime occurredAt) {
        if (invocation.notifyMode != AsyncNotifyMode.KAFKA) return;
        if (invocation.resultTopic == null || invocation.resultTopic.isBlank()) return;
        var outbox = AsyncViewMapper.buildApprovalRequiredOutboxEvent(invocation, approval, approvalPageUrl, stateVersion, occurredAt);
        outboxStore.insertIfAbsent(outbox);
        var wake = outboxWakeCallback;
        if (wake != null) wake.run();
    }

    private void enqueueOutboxIfRequested(AsyncInvocation invocation, int stateVersion, ZonedDateTime occurredAt) {
        if (invocation.notifyMode != AsyncNotifyMode.KAFKA) return;
        if (invocation.resultTopic == null || invocation.resultTopic.isBlank()) return;
        var outbox = AsyncViewMapper.buildOutboxEvent(invocation, AsyncViewMapper.EVENT_RUN_TERMINAL, stateVersion, occurredAt);
        outboxStore.insertIfAbsent(outbox);
        var wake = outboxWakeCallback;
        if (wake != null) wake.run();
    }

    public record FinalizationData(AsyncInvocationStatus status, String output, String errorCode, String errorMessage,
                                   Boolean retryable, boolean effectsMayHaveOccurred, String errorStack,
                                   TokenUsage tokenUsage, List<TranscriptEntry> transcript, String traceId,
                                   ZonedDateTime finishedAt) {
    }
}
