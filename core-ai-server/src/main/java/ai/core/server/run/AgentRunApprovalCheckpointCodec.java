package ai.core.server.run;

import ai.core.agent.Agent;
import ai.core.agent.AgentPersistence;
import ai.core.api.server.run.LLMCallRequest;
import ai.core.llm.domain.FunctionCall;
import ai.core.server.approval.ApprovalHostType;
import ai.core.server.approval.ApprovalWaitTimeoutAction;
import ai.core.server.approval.CheckpointResumeState;
import ai.core.server.approval.ToolApprovalCheckpointRecord;
import ai.core.server.approval.ToolApprovalRecord;
import ai.core.server.approval.ToolApprovalStatus;
import ai.core.server.approval.ToolApprovalStore;
import ai.core.server.approval.ToolExecutionState;
import ai.core.server.domain.AgentDefinition;
import ai.core.server.domain.AgentRun;
import ai.core.server.domain.ChannelTarget;
import ai.core.tool.approval.AgentHarnessSnapshot;
import ai.core.tool.approval.AgentPauseState;
import ai.core.tool.approval.ApprovalResumeInput;
import ai.core.tool.approval.ApprovedCallReceipt;
import ai.core.utils.JsonUtil;
import com.fasterxml.jackson.core.type.TypeReference;

import java.time.ZonedDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Builds and decodes {@link ToolApprovalRecord} and {@link ToolApprovalCheckpointRecord} snapshots
 * shared by both {@link AgentRunner} and {@link ai.core.server.async.AsyncInvocationWorker}.
 *
 * @author Stephen
 */
public final class AgentRunApprovalCheckpointCodec {
    private static final TypeReference<List<FunctionCall>> CALL_LIST_TYPE = new FunctionCallListType();
    private static final TypeReference<Map<String, Object>> VARIABLES_TYPE = new VariablesMapType();
    private static final TypeReference<List<LLMCallRequest.Attachment>> ATTACHMENT_LIST_TYPE = new AttachmentListType();

    public static PauseRecords buildRecords(PauseContext ctx) {
        var now = ctx.now() != null ? ctx.now() : ZonedDateTime.now();
        var approvalId = "apr_" + UUID.randomUUID();
        var approval = buildApprovalRecord(ctx, approvalId, now);
        var cp = buildCheckpointRecord(ctx, approvalId, now);
        return new PauseRecords(approval, cp);
    }

    private static ToolApprovalRecord buildApprovalRecord(PauseContext ctx, String approvalId, ZonedDateTime now) {
        var pending = ctx.pauseState().getPendingApproval();
        var approval = new ToolApprovalRecord();
        approval.approvalId = approvalId;
        approval.hostType = ApprovalHostType.AGENT_RUN;
        approval.hostId = ctx.runEntity().id;
        approval.runId = ctx.runEntity().id;
        approval.invocationId = ctx.invocationId();
        approval.agentId = ctx.runEntity().agentId;
        approval.initiatorUserId = ctx.runEntity().userId;
        approval.expectedApproverId = ctx.runEntity().userId;
        approval.callId = pending.callId();
        approval.toolName = pending.toolName();
        approval.toolSourceType = pending.toolSourceType();
        approval.toolNamespace = pending.toolNamespace();
        approval.toolDisplaySource = pending.toolDisplaySource();
        approval.matchedRefId = pending.matchedRefId();
        approval.canonicalArgsJson = pending.canonicalArgsJson();
        approval.argsSha256 = pending.argsSha256();
        approval.status = ToolApprovalStatus.PENDING;
        approval.executionState = ToolExecutionState.NOT_STARTED;
        approval.businessGuideUrl = pending.businessGuideUrl();
        approval.waitExpiresAt = pending.waitTimeoutSeconds() != null ? now.plusSeconds(pending.waitTimeoutSeconds()) : null;
        approval.onWaitTimeout = ApprovalWaitTimeoutAction.parseOrDefault(pending.onWaitTimeout());
        approval.createdAt = now;
        approval.updatedAt = now;
        return approval;
    }

    private static ToolApprovalCheckpointRecord buildCheckpointRecord(PauseContext ctx, String approvalId, ZonedDateTime now) {
        var snapshot = ctx.pauseState().getHarnessSnapshot();
        var cp = new ToolApprovalCheckpointRecord();
        cp.hostType = ApprovalHostType.AGENT_RUN;
        cp.hostId = ctx.runEntity().id;
        cp.runId = ctx.runEntity().id;
        cp.invocationId = ctx.invocationId();
        cp.approvalId = approvalId;
        cp.checkpointVersion = ctx.previousCheckpointVersion() + 1;
        cp.originalInput = ctx.runEntity().input != null ? ctx.runEntity().input : "";
        cp.agentPersistenceJson = ctx.agentPersistenceJson();
        cp.harnessStateJson = snapshot != null ? JsonUtil.toJson(snapshot) : "{}";
        cp.definitionSnapshotJson = JsonUtil.toJson(ctx.definition());
        cp.pendingCallJson = JsonUtil.toJson(ctx.pauseState().getPendingCall());
        cp.remainingCallsJson = JsonUtil.toJson(ctx.pauseState().getRemainingCalls());
        cp.runtimeVariablesJson = ctx.variables() != null ? JsonUtil.toJson(ctx.variables()) : "{}";
        cp.attachmentsJson = ctx.attachments() != null && !ctx.attachments().isEmpty() ? JsonUtil.toJson(ctx.attachments()) : null;
        cp.channelTargetJson = ctx.channel() != null ? JsonUtil.toJson(ctx.channel()) : null;
        cp.turnsUsed = snapshot != null ? snapshot.turnsUsed() : 0;
        cp.activeElapsedMs = snapshot != null ? snapshot.activeElapsedMs() : 0L;
        cp.pausedAt = now;
        populateUsage(cp, ctx.agent());
        cp.parentTraceId = ctx.parentTraceId();
        cp.parentSpanId = ctx.parentSpanId();
        cp.resumeState = CheckpointResumeState.WAITING;
        cp.resumeEpoch = 0L;
        cp.resumeAttempts = 0;
        cp.createdAt = now;
        cp.updatedAt = now;
        return cp;
    }

    private static void populateUsage(ToolApprovalCheckpointRecord cp, Agent agent) {
        var usage = agent.getCurrentTokenUsage();
        cp.tokenInput = usage != null ? (long) usage.getPromptTokens() : 0L;
        cp.tokenOutput = usage != null ? (long) usage.getCompletionTokens() : 0L;
        cp.tokenCached = usage != null && usage.getPromptTokensDetails() != null
                ? (long) usage.getPromptTokensDetails().cachedTokens : 0L;
        cp.costUsd = agent.getCurrentCostUsd();
    }

    public static String serializeAgent(Agent agent) {
        return new AgentPersistence().serialization(agent);
    }

    public static AgentDefinition decodeDefinition(ToolApprovalCheckpointRecord cp) {
        return JsonUtil.fromJson(AgentDefinition.class, cp.definitionSnapshotJson);
    }

    public static AgentHarnessSnapshot decodeHarness(ToolApprovalCheckpointRecord cp) {
        if (cp.harnessStateJson == null || cp.harnessStateJson.isBlank() || "{}".equals(cp.harnessStateJson.trim())) {
            return AgentHarnessSnapshot.empty(cp.originalInput);
        }
        return JsonUtil.fromJson(AgentHarnessSnapshot.class, cp.harnessStateJson);
    }

    public static FunctionCall decodePendingCall(ToolApprovalCheckpointRecord cp) {
        return JsonUtil.fromJson(FunctionCall.class, cp.pendingCallJson);
    }

    public static List<FunctionCall> decodeRemainingCalls(ToolApprovalCheckpointRecord cp) {
        if (cp.remainingCallsJson == null || cp.remainingCallsJson.isBlank()) return List.of();
        return JsonUtil.fromJson(CALL_LIST_TYPE, cp.remainingCallsJson);
    }

    public static Map<String, Object> decodeVariables(ToolApprovalCheckpointRecord cp) {
        if (cp.runtimeVariablesJson == null || cp.runtimeVariablesJson.isBlank()) return Map.of();
        return JsonUtil.fromJson(VARIABLES_TYPE, cp.runtimeVariablesJson);
    }

    public static List<LLMCallRequest.Attachment> decodeAttachments(ToolApprovalCheckpointRecord cp) {
        if (cp.attachmentsJson == null || cp.attachmentsJson.isBlank()) return List.of();
        return JsonUtil.fromJson(ATTACHMENT_LIST_TYPE, cp.attachmentsJson);
    }

    public static ChannelTarget decodeChannelTarget(ToolApprovalCheckpointRecord cp) {
        if (cp.channelTargetJson == null || cp.channelTargetJson.isBlank()) return null;
        return JsonUtil.fromJson(ChannelTarget.class, cp.channelTargetJson);
    }

    public static ApprovalResumeInput buildResumeInput(ToolApprovalCheckpointRecord cp, ToolApprovalRecord approval,
                                                       Agent agent, ToolApprovalStore approvalStore) {
        var snapshot = decodeHarness(cp);
        var pendingCall = decodePendingCall(cp);
        var remainingCalls = decodeRemainingCalls(cp);
        boolean approved = approval.status == ToolApprovalStatus.APPROVED;

        if (approved && !isTargetToolAvailable(agent, approval)) {
            if (approvalStore != null) {
                approvalStore.markExecutionSkipped(approval.approvalId, "TOOL_UNAVAILABLE_ON_RESUME", ZonedDateTime.now());
            }
            return new ApprovalResumeInput(
                    approval.approvalId, false,
                    "[TOOL_UNAVAILABLE_ON_RESUME] Approved tool '" + approval.toolName + "' is no longer available in the registry.",
                    pendingCall, null, remainingCalls, snapshot, null, null);
        }

        ApprovedCallReceipt receipt = approved
                ? new ApprovedCallReceipt(approval.approvalId, approval.callId, approval.toolName, approval.argsSha256)
                : null;
        String denyReason = approval.status == ToolApprovalStatus.EXPIRED
                ? "Approval wait timeout expired without user approval."
                : approval.decisionReason;

        Runnable beforeExecute = approved && approvalStore != null ? () -> {
            if (!approvalStore.markExecutionStarting(approval.approvalId, ZonedDateTime.now())) {
                throw new IllegalStateException("APPROVAL_EXECUTION_LOCK_FAILED: approval=" + approval.approvalId);
            }
        } : null;
        Runnable afterExecute = approved && approvalStore != null
                ? () -> approvalStore.markExecutionFinished(approval.approvalId, ZonedDateTime.now())
                : null;

        return new ApprovalResumeInput(
                approval.approvalId, approved, denyReason, pendingCall, receipt,
                remainingCalls, snapshot, beforeExecute, afterExecute);
    }

    private static boolean isTargetToolAvailable(Agent agent, ToolApprovalRecord approval) {
        if (agent == null || agent.getExecutionContext() == null) return true;
        var registry = agent.getExecutionContext().getToolRegistry();
        if (registry == null) return true;
        var mat = registry.materialize(agent.getExecutionContext());
        var tool = mat.getDispatchMap().get(approval.toolName);
        if (tool == null) return false;
        if (approval.toolSourceType != null && !approval.toolSourceType.isBlank()
                && !approval.toolSourceType.equals(tool.getSourceType())) {
            return false;
        }
        return approval.toolNamespace == null || approval.toolNamespace.isBlank()
                || approval.toolNamespace.equals(tool.getNamespace());
    }

    private AgentRunApprovalCheckpointCodec() {
    }

    public record PauseContext(AgentRun runEntity, AgentDefinition definition, Agent agent, AgentPauseState pauseState,
                               String agentPersistenceJson, Map<String, Object> variables,
                               List<LLMCallRequest.Attachment> attachments, ChannelTarget channel,
                               String invocationId, int previousCheckpointVersion,
                               String parentTraceId, String parentSpanId, ZonedDateTime now) {
    }

    public record PauseRecords(ToolApprovalRecord approval, ToolApprovalCheckpointRecord checkpoint) {
    }

    private static final class FunctionCallListType extends TypeReference<List<FunctionCall>> {
    }

    private static final class VariablesMapType extends TypeReference<Map<String, Object>> {
    }

    private static final class AttachmentListType extends TypeReference<List<LLMCallRequest.Attachment>> {
    }
}
