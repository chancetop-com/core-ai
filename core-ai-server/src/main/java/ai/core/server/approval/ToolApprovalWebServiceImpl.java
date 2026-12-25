package ai.core.server.approval;

import ai.core.api.server.ToolApprovalWebService;
import ai.core.api.server.approval.ApprovalDecisionActionView;
import ai.core.api.server.approval.ApprovalDecisionRequest;
import ai.core.api.server.approval.ApprovalDecisionResponse;
import ai.core.api.server.approval.IssueAuthUrlRequest;
import ai.core.api.server.approval.IssueAuthUrlResponse;
import ai.core.api.server.approval.ListApprovalsRequest;
import ai.core.api.server.approval.ListApprovalsResponse;
import ai.core.api.server.approval.PreviewApprovalRequest;
import ai.core.api.server.approval.ResumeApprovalRequest;
import ai.core.api.server.approval.ToolApprovalStatusView;
import ai.core.api.server.approval.ToolApprovalView;
import ai.core.api.server.approval.ToolExecutionStateView;
import ai.core.server.artifact.PublicUrlConfiguration;
import ai.core.server.rbac.PermissionsBypass;
import ai.core.server.web.auth.AuthContext;
import core.framework.inject.Inject;
import core.framework.log.ActionLogContext;
import core.framework.web.WebContext;
import core.framework.web.exception.BadRequestException;
import core.framework.web.exception.ForbiddenException;

/**
 * Unified authenticated HTTP controller for tool call user approvals (all routes protected by AuthInterceptor).
 *
 * @author Stephen
 */
@PermissionsBypass
public class ToolApprovalWebServiceImpl implements ToolApprovalWebService {
    @Inject
    WebContext webContext;
    @Inject
    ToolApprovalService approvalService;
    @Inject
    PublicUrlConfiguration publicUrlConfiguration;

    @Override
    public ListApprovalsResponse list(ListApprovalsRequest request) {
        var caller = callerIdentity();
        var status = request != null && request.status != null ? ToolApprovalStatus.valueOf(request.status.name()) : ToolApprovalStatus.PENDING;
        var hostType = request != null && request.hostType != null ? ApprovalHostType.valueOf(request.hostType.name()) : null;
        var agentId = request != null ? request.agentId : null;
        int limit = request != null && request.limit != null ? request.limit : 50;
        int offset = request != null && request.offset != null ? request.offset : 0;
        var result = approvalService.listInbox(caller, status, hostType, agentId, limit, offset);
        var response = new ListApprovalsResponse();
        response.approvals = result.items().stream()
                .map(r -> ToolApprovalViewMapper.toDetailView(r, publicUrlConfiguration, approvalService.canUserDecide(r, caller), false))
                .toList();
        return response;
    }

    @Override
    public ToolApprovalView get(String approvalId) {
        var caller = callerIdentity();
        ActionLogContext.put("approval_id", approvalId);
        var record = approvalService.getForViewer(approvalId, caller);
        return ToolApprovalViewMapper.toDetailView(record, publicUrlConfiguration, approvalService.canUserDecide(record, caller), false);
    }

    @Override
    public ToolApprovalView preview(String approvalId, PreviewApprovalRequest request) {
        var caller = callerIdentity();
        ActionLogContext.put("approval_id", approvalId);
        var token = request != null ? request.token : null;
        var record = approvalService.preview(approvalId, token, caller);
        return ToolApprovalViewMapper.toDetailView(record, publicUrlConfiguration, true, false);
    }

    @Override
    public ApprovalDecisionResponse decide(String approvalId, ApprovalDecisionRequest request) {
        if (request == null || request.decision == null) {
            throw new BadRequestException("decision is required", "INVALID_DECISION");
        }
        var caller = callerIdentity();
        ActionLogContext.put("approval_id", approvalId);
        var command = new ToolApprovalService.DecideCommand(
                request.decision == ApprovalDecisionActionView.APPROVE,
                request.reason,
                request.externalRef,
                request.token,
                request.expectedArgsSha256,
                null
        );
        var result = approvalService.decide(approvalId, command, caller);
        return toDecisionResponse(result);
    }

    @Override
    public ApprovalDecisionResponse resume(String approvalId, ResumeApprovalRequest request) {
        var decisionRequest = new ApprovalDecisionRequest();
        decisionRequest.decision = ApprovalDecisionActionView.APPROVE;
        if (request != null) {
            decisionRequest.reason = request.reason;
            decisionRequest.externalRef = request.externalRef;
            decisionRequest.expectedArgsSha256 = request.expectedArgsSha256;
        }
        return decide(approvalId, decisionRequest);
    }

    @Override
    public IssueAuthUrlResponse issueAuthUrl(String approvalId, IssueAuthUrlRequest request) {
        var caller = callerIdentity();
        ActionLogContext.put("approval_id", approvalId);
        boolean rotate = request != null && Boolean.TRUE.equals(request.rotate);
        Integer ttl = request != null ? request.tokenTtlSeconds : null;
        var issued = approvalService.issueCapabilityUrl(approvalId, caller, rotate, ttl, "AUTH_URL_API");
        var response = new IssueAuthUrlResponse();
        response.authUrl = issued.authUrl();
        response.approvalPageUrl = issued.approvalPageUrl();
        response.tokenId = issued.tokenId();
        response.tokenExpiresAt = issued.tokenExpiresAt();
        response.waitExpiresAt = issued.waitExpiresAt();
        return response;
    }

    @Override
    public ListApprovalsResponse listByRun(String runId) {
        return listByHost(ApprovalHostType.AGENT_RUN, runId);
    }

    @Override
    public ListApprovalsResponse listBySession(String sessionId) {
        return listByHost(ApprovalHostType.SESSION, sessionId);
    }

    private ListApprovalsResponse listByHost(ApprovalHostType hostType, String hostId) {
        var caller = callerIdentity();
        if (!approvalService.canUserReadHost(hostType, hostId, caller)) {
            throw new ForbiddenException("no access to approvals for " + hostType + " " + hostId);
        }
        var items = approvalService.findByHost(hostType, hostId);
        var response = new ListApprovalsResponse();
        response.approvals = items.stream()
                .map(r -> ToolApprovalViewMapper.toDetailView(r, publicUrlConfiguration, approvalService.canUserDecide(r, caller), false))
                .toList();
        return response;
    }

    private ApprovalDecisionResponse toDecisionResponse(ToolApprovalService.DecisionResult result) {
        var response = new ApprovalDecisionResponse();
        response.approvalId = result.approvalId();
        response.status = ToolApprovalStatusView.valueOf(result.status().name());
        response.executionState = ToolExecutionStateView.valueOf(result.executionState().name());
        response.decidedAt = result.decidedAt();
        response.decisionExternalRef = result.decisionExternalRef();
        return response;
    }

    private ToolApprovalService.CallerIdentity callerIdentity() {
        var userId = AuthContext.userId(webContext);
        boolean humanSession = AuthContext.isHumanSession(webContext);
        var keyId = AuthContext.keyId(webContext);
        var ip = webContext.request() != null ? webContext.request().clientIP() : null;
        return new ToolApprovalService.CallerIdentity(userId, humanSession, keyId, ip);
    }
}
