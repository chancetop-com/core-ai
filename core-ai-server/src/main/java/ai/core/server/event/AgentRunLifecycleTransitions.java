package ai.core.server.event;

import ai.core.event.EventStore;
import ai.core.event.EventTriggerPrompt;
import ai.core.event.EventTypes;
import ai.core.event.NewEvent;
import ai.core.server.agent.AgentDefinitionStore;
import ai.core.server.approval.ApprovalHostType;
import ai.core.server.approval.ToolApprovalCheckpointRecord;
import ai.core.server.approval.ToolApprovalRecord;
import ai.core.server.approval.ToolApprovalService;
import ai.core.server.domain.AgentRun;
import ai.core.server.domain.RunStatus;
import ai.core.server.run.AgentRunStore;
import core.framework.db.Database;
import core.framework.inject.Inject;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Duration;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.function.BooleanSupplier;

/**
 * Single transactional gateway for all {@link AgentRun} lifecycle transitions. Every state mutation
 * method assumes an active transaction (managed by the caller or {@link #inTransaction(BooleanSupplier)})
 * and appends the matching {@code agent.run.started} or {@code agent.run.ended} event in the same transaction.
 *
 * @author stephen
 */
public class AgentRunLifecycleTransitions {
    private static final Logger LOGGER = LoggerFactory.getLogger(AgentRunLifecycleTransitions.class);
    private static final String DEDUPE_STARTED = "started";
    private static final String DEDUPE_ENDED = "ended";
    private static final int MAX_ARGS_PREVIEW_CHARS = 2048;

    public static AgentRunLifecycleTransitions withoutEvents(AgentRunStore agentRunStore) {
        var transitions = new AgentRunLifecycleTransitions();
        transitions.agentRunStore = agentRunStore;
        return transitions;
    }

    public static String outcomeOf(RunStatus status) {
        if (status == null) return "failed";
        return switch (status) {
            case COMPLETED -> "completed";
            case TIMEOUT -> "timeout";
            case CANCELLED -> "cancelled";
            case REJECTED -> "rejected";
            case SKIPPED -> "skipped";
            default -> "failed";
        };
    }

    @Inject
    public Database database;
    @Inject
    public AgentRunStore agentRunStore;
    @Inject
    public EventStore eventStore;
    @Inject
    public AgentDefinitionStore agentDefinitionStore;

    private volatile Runnable afterCommitWake;
    private volatile ToolApprovalService toolApprovalService;

    public void setAfterCommitWake(Runnable afterCommitWake) {
        this.afterCommitWake = afterCommitWake;
    }

    public void setToolApprovalService(ToolApprovalService toolApprovalService) {
        this.toolApprovalService = toolApprovalService;
    }

    public boolean inTransaction(BooleanSupplier work) {
        if (database == null) {
            return work.getAsBoolean();
        }
        boolean committed;
        try (var tx = database.beginTransaction()) {
            committed = work.getAsBoolean();
            if (committed) {
                tx.commit();
            } else {
                tx.rollback();
            }
        }
        if (committed) notifyAfterCommit();
        return committed;
    }

    public void inTransaction(Runnable work) {
        if (database == null) {
            work.run();
            return;
        }
        try (var tx = database.beginTransaction()) {
            work.run();
            tx.commit();
        }
        notifyAfterCommit();
    }

    public boolean markRunningInTransaction(String runId, ZonedDateTime startedAt) {
        return inTransaction(() -> markRunning(runId, startedAt));
    }

    public boolean markRunning(String runId, ZonedDateTime startedAt) {
        if (!agentRunStore.markRunningIfPending(runId, startedAt)) return false;
        if (eventStore == null) return true;
        var run = agentRunStore.get(runId).orElse(null);
        appendStartedEvent(runId, run, startedAt);
        return true;
    }

    public boolean finishInTransaction(AgentRun runEntity) {
        return inTransaction(() -> finish(runEntity));
    }

    public boolean finish(AgentRun runEntity) {
        if (!agentRunStore.replaceIfUnfinished(runEntity)) return false;
        if (eventStore == null) return true;
        appendEndedEvent(runEntity, runEntity.completedAt);
        return true;
    }

    public boolean completeLlmCallInTransaction(AgentRun runEntity) {
        return finishInTransaction(runEntity);
    }

    public boolean completeLlmCall(AgentRun runEntity) {
        return finish(runEntity);
    }

    public boolean cancelInTransaction(String runId, ZonedDateTime completedAt) {
        return inTransaction(() -> cancel(runId, completedAt));
    }

    public boolean cancel(String runId, ZonedDateTime completedAt) {
        if (!agentRunStore.cancelIfUnfinished(runId, completedAt)) return false;
        if (toolApprovalService != null) {
            toolApprovalService.cancelPendingInCurrentTransaction(ApprovalHostType.AGENT_RUN, runId, "run cancelled", completedAt);
        }
        if (eventStore == null) return true;
        var run = agentRunStore.get(runId).orElse(null);
        appendEndedFromSnapshot(runId, run, RunStatus.CANCELLED, null, "cancelled", completedAt);
        return true;
    }

    public boolean parkForApprovalInTransaction(AgentRun runEntity, ToolApprovalRecord approval,
                                                ToolApprovalCheckpointRecord checkpoint, String approvalPageUrl,
                                                ToolApprovalService approvalService) {
        return inTransaction(() -> parkForApproval(runEntity, approval, checkpoint, approvalPageUrl, approvalService));
    }

    public boolean parkForApproval(AgentRun runEntity, ToolApprovalRecord approval,
                                   ToolApprovalCheckpointRecord checkpoint, String approvalPageUrl,
                                   ToolApprovalService approvalService) {
        runEntity.status = RunStatus.WAITING_APPROVAL;
        if (!agentRunStore.markWaitingApproval(runEntity)) return false;
        if (approvalService != null) {
            approvalService.parkInCurrentTransaction(approval, checkpoint);
        }
        if (eventStore != null) {
            appendWaitingForApprovalEvent(runEntity, approval, approvalPageUrl);
        }
        return true;
    }

    public boolean expireWaitingApprovalInTransaction(String runId, String error, ZonedDateTime completedAt) {
        return inTransaction(() -> expireWaitingApproval(runId, error, completedAt));
    }

    public boolean expireWaitingApproval(String runId, String error, ZonedDateTime completedAt) {
        if (!agentRunStore.expireWaitingApproval(runId, error, completedAt)) return false;
        if (eventStore == null) return true;
        var run = agentRunStore.get(runId).orElse(null);
        appendEndedFromSnapshot(runId, run, RunStatus.TIMEOUT, null, error, completedAt);
        return true;
    }

    public boolean rejectInTransaction(AgentRun runEntity, String scope) {
        return inTransaction(() -> reject(runEntity, scope));
    }

    public boolean reject(AgentRun runEntity, String scope) {
        runEntity.status = RunStatus.REJECTED;
        if (runEntity.completedAt == null) runEntity.completedAt = ZonedDateTime.now();
        runEntity.error = "rejected by runtime admission: " + scope;
        if (!agentRunStore.rejectIfPending(runEntity)) return false;
        if (eventStore == null) return true;
        appendEndedEvent(runEntity, runEntity.completedAt);
        return true;
    }

    public void insertSkippedInTransaction(AgentRun runEntity) {
        inTransaction(() -> insertSkipped(runEntity));
    }

    public void insertSkipped(AgentRun runEntity) {
        runEntity.status = RunStatus.SKIPPED;
        if (runEntity.completedAt == null) runEntity.completedAt = runEntity.startedAt;
        agentRunStore.insert(runEntity);
        if (eventStore == null) return;
        appendEndedEvent(runEntity, runEntity.completedAt);
    }

    public boolean reconciledInTransaction(String runId, boolean completed, String output, String error, ZonedDateTime completedAt) {
        return inTransaction(() -> reconciled(runId, completed, output, error, completedAt));
    }

    public boolean reconciled(String runId, boolean completed, String output, String error, ZonedDateTime completedAt) {
        if (!agentRunStore.reconcileIfUnfinished(runId, completed, output, error, completedAt)) return false;
        if (eventStore == null) return true;
        var run = agentRunStore.get(runId).orElse(null);
        var status = completed ? RunStatus.COMPLETED : RunStatus.FAILED;
        appendEndedFromSnapshot(runId, run, status, completed ? output : null, completed ? null : error, completedAt);
        return true;
    }

    public boolean failInterruptedInTransaction(String runId, String error, ZonedDateTime completedAt) {
        return inTransaction(() -> failInterrupted(runId, error, completedAt));
    }

    public boolean failInterrupted(String runId, String error, ZonedDateTime completedAt) {
        if (!agentRunStore.failIfUnfinished(runId, error, completedAt)) return false;
        if (eventStore == null) return true;
        var run = agentRunStore.get(runId).orElse(null);
        appendEndedFromSnapshot(runId, run, RunStatus.FAILED, null, error, completedAt);
        return true;
    }

    private void appendStartedEvent(String runId, AgentRun run, ZonedDateTime startedAt) {
        var occurredAt = startedAt != null ? startedAt.toInstant() : Instant.now();
        var payload = new LinkedHashMap<String, Object>();
        if (run != null) {
            putIfNotNull(payload, "agentId", run.agentId);
            putIfNotNull(payload, "agentName", resolveAgentName(run.agentId));
            putIfNotNull(payload, "userId", run.userId);
            if (run.triggeredBy != null) payload.put("triggeredBy", run.triggeredBy.name());
            if (run.queuedAt != null && startedAt != null) {
                payload.put("queuedMs", Math.max(0L, Duration.between(run.queuedAt, startedAt).toMillis()));
            }
            putIfNotNull(payload, "traceId", run.traceId);
        }
        payload.put("startedAt", occurredAt.toString());
        eventStore.append(NewEvent.of(EventTypes.AGENT_RUN_STARTED, EventTypes.SUBJECT_AGENT_RUN,
                runId, DEDUPE_STARTED, occurredAt, payload));
    }

    private void appendWaitingForApprovalEvent(AgentRun run, ToolApprovalRecord approval, String approvalPageUrl) {
        var occurredAt = approval.createdAt != null ? approval.createdAt.toInstant() : Instant.now();
        var payload = new LinkedHashMap<String, Object>();
        payload.put("waitingKind", "tool_approval");
        payload.put("approvalId", approval.approvalId);
        payload.put("hostType", approval.hostType.name());
        payload.put("hostId", approval.hostId);
        putIfNotNull(payload, "runId", run.id);
        putIfNotNull(payload, "agentId", run.agentId);
        putIfNotNull(payload, "agentName", resolveAgentName(run.agentId));
        putIfNotNull(payload, "callId", approval.callId);
        putIfNotNull(payload, "toolName", approval.toolName);
        putIfNotNull(payload, "toolSourceType", approval.toolSourceType);
        if (approval.canonicalArgsJson != null) {
            payload.put("argsPreview", EventTriggerPrompt.truncateChars(approval.canonicalArgsJson, MAX_ARGS_PREVIEW_CHARS));
        }
        putIfNotNull(payload, "argsSha256", approval.argsSha256);
        putIfNotNull(payload, "approvalPageUrl", approvalPageUrl);
        putIfNotNull(payload, "businessGuideUrl", approval.businessGuideUrl);
        if (approval.waitExpiresAt != null) {
            payload.put("waitExpiresAt", approval.waitExpiresAt.toInstant().toString());
        }
        payload.put("occurredAt", occurredAt.toString());
        eventStore.append(NewEvent.of(EventTypes.AGENT_RUN_WAITING_FOR_INPUT, EventTypes.SUBJECT_AGENT_RUN,
                run.id, "waiting_approval:" + approval.approvalId, occurredAt, payload));
    }

    private void appendEndedEvent(AgentRun run, ZonedDateTime completedAt) {
        appendEndedFromSnapshot(run.id, run, run.status, run.output, run.error, completedAt);
    }

    private void appendEndedFromSnapshot(String runId, AgentRun run, RunStatus status,
                                         String output, String error, ZonedDateTime completedAt) {
        var occurredAt = completedAt != null ? completedAt.toInstant() : Instant.now();
        var payload = new LinkedHashMap<String, Object>();
        var effectiveStatus = status != null ? status : RunStatus.FAILED;
        payload.put("outcome", outcomeOf(effectiveStatus));
        payload.put("status", effectiveStatus.name());
        populateReasonAndPreview(payload, output, error);
        populateRunMetadata(payload, run, completedAt, occurredAt);
        eventStore.append(NewEvent.of(EventTypes.AGENT_RUN_ENDED, EventTypes.SUBJECT_AGENT_RUN,
                runId, DEDUPE_ENDED, occurredAt, payload));
    }

    private void populateReasonAndPreview(Map<String, Object> payload, String output, String error) {
        if (error != null && !error.isBlank()) {
            var reason = EventTriggerPrompt.truncateChars(error.trim(), EventTriggerPrompt.MAX_ERROR_SUMMARY_CHARS);
            payload.put("reason", reason);
            payload.put("error", reason);
        }
        if (output != null && !output.isEmpty()) {
            boolean truncated = output.length() > EventTriggerPrompt.MAX_OUTPUT_PREVIEW_CHARS;
            payload.put("outputPreview", EventTriggerPrompt.truncateChars(output, EventTriggerPrompt.MAX_OUTPUT_PREVIEW_CHARS));
            payload.put("outputTruncated", truncated);
        } else {
            payload.put("outputTruncated", Boolean.FALSE);
        }
    }

    private void populateRunMetadata(Map<String, Object> payload, AgentRun run, ZonedDateTime completedAt, Instant occurredAt) {
        if (run != null) {
            putIfNotNull(payload, "agentId", run.agentId);
            putIfNotNull(payload, "agentName", resolveAgentName(run.agentId));
            putIfNotNull(payload, "userId", run.userId);
            if (run.triggeredBy != null) payload.put("triggeredBy", run.triggeredBy.name().toLowerCase(Locale.ROOT));
            putIfNotNull(payload, "traceId", run.traceId);
            if (run.startedAt != null && completedAt != null) {
                payload.put("durationMs", Math.max(0L, Duration.between(run.startedAt, completedAt).toMillis()));
            }
            if (run.tokenUsage != null) {
                payload.put("tokenUsage", Map.of(
                        "input", run.tokenUsage.input != null ? run.tokenUsage.input : 0L,
                        "output", run.tokenUsage.output != null ? run.tokenUsage.output : 0L));
            }
        }
        payload.put("completedAt", occurredAt.toString());
    }

    private String resolveAgentName(String agentId) {
        if (agentId == null || agentDefinitionStore == null) return null;
        try {
            return agentDefinitionStore.get(agentId).map(d -> d.name).orElse(null);
        } catch (RuntimeException e) {
            LOGGER.debug("failed to resolve agent name for event payload, agentId={}", agentId, e);
            return null;
        }
    }

    private void putIfNotNull(Map<String, Object> map, String key, Object value) {
        if (value != null) map.put(key, value);
    }

    private void notifyAfterCommit() {
        var wake = afterCommitWake;
        if (wake == null) return;
        try {
            wake.run();
        } catch (RuntimeException e) {
            LOGGER.debug("afterCommit wake callback failed", e);
        }
    }
}
