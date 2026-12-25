package ai.core.server.approval;

import ai.core.api.server.approval.ApprovalHostTypeView;
import ai.core.api.server.approval.PendingApprovalView;
import ai.core.api.server.approval.ToolApprovalStatusView;
import ai.core.api.server.approval.ToolApprovalView;
import ai.core.api.server.approval.ToolExecutionStateView;
import ai.core.server.artifact.PublicUrlConfiguration;

import java.time.Duration;
import java.time.ZonedDateTime;

/**
 * Maps internal tool approval records to public API views.
 *
 * @author Stephen
 */
public final class ToolApprovalViewMapper {
    private static final String EPHEMERAL_NOTICE = "Temporary sandbox files outside persistent /workspace are released while waiting for approval.";

    public static PendingApprovalView toPendingView(ToolApprovalRecord record, PublicUrlConfiguration urls,
                                                    String authUrl) {
        if (record == null) return null;
        var view = new PendingApprovalView();
        view.approvalId = record.approvalId;
        view.hostType = ApprovalHostTypeView.valueOf(record.hostType.name());
        view.hostId = record.hostId;
        view.callId = record.callId;
        view.toolName = record.toolName;
        view.toolSourceType = record.toolSourceType;
        view.toolDisplaySource = record.toolDisplaySource;
        view.canonicalArgsJson = record.canonicalArgsJson;
        view.argsSha256 = record.argsSha256;
        view.approvalPageUrl = urls != null ? urls.toolApprovalPageUrl(record.approvalId) : "/approvals/" + record.approvalId;
        view.authUrl = authUrl;
        view.waitExpiresAt = record.waitExpiresAt;
        view.businessGuideUrl = record.businessGuideUrl;
        view.createdAt = record.createdAt != null ? record.createdAt : ZonedDateTime.now();
        return view;
    }

    public static ToolApprovalView toDetailView(ToolApprovalRecord record, PublicUrlConfiguration urls,
                                                boolean canDecide, boolean hasSandbox) {
        var view = new ToolApprovalView();
        view.approvalId = record.approvalId;
        view.hostType = ApprovalHostTypeView.valueOf(record.hostType.name());
        view.hostId = record.hostId;
        view.runId = record.runId;
        view.sessionId = record.sessionId;
        view.a2aTaskId = record.a2aTaskId;
        view.agentId = record.agentId;
        view.initiatorUserId = record.initiatorUserId;
        view.expectedApproverId = record.expectedApproverId;
        view.callId = record.callId;
        view.toolName = record.toolName;
        view.toolSourceType = record.toolSourceType;
        view.toolNamespace = record.toolNamespace;
        view.toolDisplaySource = record.toolDisplaySource;
        view.canonicalArgsJson = record.canonicalArgsJson;
        view.argsSha256 = record.argsSha256;
        view.status = ToolApprovalStatusView.valueOf(record.status.name());
        view.executionState = ToolExecutionStateView.valueOf(record.executionState.name());
        view.decidedBy = record.decidedBy;
        view.decidedChannel = record.decidedChannel != null ? record.decidedChannel.name() : null;
        view.decidedKeyId = record.decidedKeyId;
        view.decisionReason = record.decisionReason;
        view.decisionExternalRef = record.decisionExternalRef;
        view.businessGuideUrl = record.businessGuideUrl;
        view.decidedAt = record.decidedAt;
        view.waitExpiresAt = record.waitExpiresAt;
        view.createdAt = record.createdAt;
        view.updatedAt = record.updatedAt;
        view.waitingSeconds = record.status == ToolApprovalStatus.PENDING && record.createdAt != null
                ? Math.max(0L, Duration.between(record.createdAt, ZonedDateTime.now()).getSeconds())
                : 0L;
        view.approvalPageUrl = urls != null ? urls.toolApprovalPageUrl(record.approvalId) : "/approvals/" + record.approvalId;
        view.sandboxEphemeralNotice = hasSandbox ? EPHEMERAL_NOTICE : null;
        view.canDecide = canDecide;
        return view;
    }

    private ToolApprovalViewMapper() {
    }
}
