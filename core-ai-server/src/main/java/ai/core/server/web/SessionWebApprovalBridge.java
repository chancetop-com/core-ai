package ai.core.server.web;

import ai.core.api.server.approval.PendingApprovalView;
import ai.core.api.server.session.ApprovalDecision;
import ai.core.api.server.session.ApproveToolCallRequest;
import ai.core.server.approval.ApprovalChannel;
import ai.core.server.approval.ApprovalHostType;
import ai.core.server.approval.ToolApprovalService;
import ai.core.server.approval.ToolApprovalViewMapper;
import ai.core.server.artifact.PublicUrlConfiguration;
import ai.core.server.web.auth.AuthContext;
import core.framework.web.WebContext;
import core.framework.web.exception.ConflictException;

/**
 * Bridges {@link AgentSessionWebServiceImpl} to the host-agnostic {@link ToolApprovalService}
 * without exceeding controller file-length limits.
 *
 * @author Stephen
 */
public class SessionWebApprovalBridge {
    private final ToolApprovalService approvalService;
    private final PublicUrlConfiguration publicUrlConfiguration;

    public SessionWebApprovalBridge(ToolApprovalService approvalService, PublicUrlConfiguration publicUrlConfiguration) {
        this.approvalService = approvalService;
        this.publicUrlConfiguration = publicUrlConfiguration;
    }

    public void requireNotWaitingApproval(String sessionId) {
        if (approvalService == null || sessionId == null) return;
        if (approvalService.findPendingByHost(ApprovalHostType.SESSION, sessionId).isPresent()) {
            throw new ConflictException("session is waiting for tool approval", "SESSION_WAITING_APPROVAL");
        }
    }

    public boolean tryDecide(String sessionId, ApproveToolCallRequest request, WebContext webContext) {
        if (approvalService == null || sessionId == null || request == null || webContext == null) return false;
        var pending = approvalService.findPendingByHost(ApprovalHostType.SESSION, sessionId).orElse(null);
        if (pending == null) return false;
        var callId = request.callId != null && !request.callId.isBlank() ? request.callId : pending.callId;
        var userId = AuthContext.userId(webContext);
        var keyId = AuthContext.keyId(webContext);
        boolean humanSession = AuthContext.isHumanSession(webContext);
        var clientIp = webContext.request() != null ? webContext.request().clientIP() : null;
        var caller = new ToolApprovalService.CallerIdentity(userId, humanSession, keyId, clientIp);
        boolean approve = request.decision == ApprovalDecision.APPROVE
                || request.decision == ApprovalDecision.APPROVE_SESSION
                || request.decision == ApprovalDecision.APPROVE_ALWAYS;
        var channel = humanSession ? ApprovalChannel.USER_SESSION : ApprovalChannel.API_KEY;
        var cmd = new ToolApprovalService.DecideCommand(approve, null, null, null, null, channel);
        approvalService.decideByHostCall(ApprovalHostType.SESSION, sessionId, callId, cmd, caller);
        return true;
    }

    public PendingApprovalView pendingView(String sessionId) {
        if (approvalService == null || sessionId == null) return null;
        return approvalService.findPendingByHost(ApprovalHostType.SESSION, sessionId)
                .map(record -> ToolApprovalViewMapper.toPendingView(record, publicUrlConfiguration, null))
                .orElse(null);
    }

    public boolean isWaitingApproval(String sessionId) {
        return approvalService != null && sessionId != null
                && approvalService.findPendingByHost(ApprovalHostType.SESSION, sessionId).isPresent();
    }
}
