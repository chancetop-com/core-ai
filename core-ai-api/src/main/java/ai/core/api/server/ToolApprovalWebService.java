package ai.core.api.server;

import ai.core.api.server.approval.ApprovalDecisionRequest;
import ai.core.api.server.approval.ApprovalDecisionResponse;
import ai.core.api.server.approval.IssueAuthUrlRequest;
import ai.core.api.server.approval.IssueAuthUrlResponse;
import ai.core.api.server.approval.ListApprovalsRequest;
import ai.core.api.server.approval.ListApprovalsResponse;
import ai.core.api.server.approval.PreviewApprovalRequest;
import ai.core.api.server.approval.ResumeApprovalRequest;
import ai.core.api.server.approval.ToolApprovalView;
import core.framework.api.web.service.GET;
import core.framework.api.web.service.POST;
import core.framework.api.web.service.Path;
import core.framework.api.web.service.PathParam;

/**
 * @author Stephen
 */
public interface ToolApprovalWebService {
    @GET
    @Path("/api/approvals")
    ListApprovalsResponse list(ListApprovalsRequest request);

    @GET
    @Path("/api/approvals/:approvalId")
    ToolApprovalView get(@PathParam("approvalId") String approvalId);

    @POST
    @Path("/api/approvals/:approvalId/preview")
    ToolApprovalView preview(@PathParam("approvalId") String approvalId, PreviewApprovalRequest request);

    @POST
    @Path("/api/approvals/:approvalId/decision")
    ApprovalDecisionResponse decide(@PathParam("approvalId") String approvalId, ApprovalDecisionRequest request);

    @POST
    @Path("/api/approvals/:approvalId/resume")
    ApprovalDecisionResponse resume(@PathParam("approvalId") String approvalId, ResumeApprovalRequest request);

    @POST
    @Path("/api/approvals/:approvalId/auth-url")
    IssueAuthUrlResponse issueAuthUrl(@PathParam("approvalId") String approvalId, IssueAuthUrlRequest request);

    @GET
    @Path("/api/runs/:runId/approvals")
    ListApprovalsResponse listByRun(@PathParam("runId") String runId);

    @GET
    @Path("/api/sessions/:sessionId/approvals")
    ListApprovalsResponse listBySession(@PathParam("sessionId") String sessionId);
}
