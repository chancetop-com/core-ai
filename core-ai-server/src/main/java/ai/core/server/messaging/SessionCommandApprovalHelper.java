package ai.core.server.messaging;

import ai.core.server.approval.ApprovalHostType;
import ai.core.server.approval.ToolApprovalService;
import ai.core.server.session.SessionApprovalHostAdapter;
import ai.core.utils.JsonUtil;
import core.framework.web.exception.ConflictException;

import java.util.Map;

/**
 * Bridges session command handling with the host-agnostic tool approval subsystem:
 * blocks concurrent user messages while waiting for approval, cancels pending approvals
 * on explicit cancel/close, and dispatches cross-pod {@code RESUME_APPROVAL} commands.
 *
 * @author Stephen
 */
public class SessionCommandApprovalHelper {
    private final ToolApprovalService approvalService;
    private final SessionApprovalHostAdapter hostAdapter;

    public SessionCommandApprovalHelper(ToolApprovalService approvalService, SessionApprovalHostAdapter hostAdapter) {
        this.approvalService = approvalService;
        this.hostAdapter = hostAdapter;
    }

    public void requireNotWaitingApproval(String sessionId) {
        if (approvalService == null || sessionId == null) return;
        if (approvalService.findPendingByHost(ApprovalHostType.SESSION, sessionId).isPresent()) {
            throw new ConflictException("session is waiting for tool approval", "SESSION_WAITING_APPROVAL");
        }
    }

    public void handleResumeApproval(SessionCommand command) {
        if (hostAdapter == null) return;
        var payload = JsonUtil.fromJson(Map.class, command.payload());
        var approvalId = payload != null ? (String) payload.get("approvalId") : null;
        if (approvalId != null && !approvalId.isBlank()) {
            var epochObj = payload.get("resumeEpoch");
            long epoch = epochObj instanceof Number num ? num.longValue() : 0L;
            hostAdapter.executeLocalResume(command.sessionId(), approvalId, epoch);
        }
    }

    public boolean cancelPending(String sessionId, String reason) {
        if (approvalService == null || sessionId == null) return false;
        var now = approvalService.now();
        if (approvalService.database != null) {
            try (var tx = approvalService.database.beginTransaction()) {
                boolean cancelled = approvalService.cancelPendingInCurrentTransaction(ApprovalHostType.SESSION, sessionId, reason, now);
                tx.commit();
                return cancelled;
            }
        }
        return approvalService.cancelPendingInCurrentTransaction(ApprovalHostType.SESSION, sessionId, reason, now);
    }
}
