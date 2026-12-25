package ai.core.api.server.approval;

import core.framework.api.web.service.QueryParam;

/**
 * @author Stephen
 */
public class ListApprovalsRequest {
    @QueryParam(name = "status")
    public ToolApprovalStatusView status;

    @QueryParam(name = "host_type")
    public ApprovalHostTypeView hostType;

    @QueryParam(name = "agent_id")
    public String agentId;

    @QueryParam(name = "limit")
    public Integer limit;

    @QueryParam(name = "offset")
    public Integer offset;
}
