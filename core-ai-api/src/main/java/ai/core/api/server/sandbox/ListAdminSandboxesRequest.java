package ai.core.api.server.sandbox;

import core.framework.api.web.service.QueryParam;

/**
 * @author xander
 */
public class ListAdminSandboxesRequest {
    @QueryParam(name = "q")
    public String q;

    @QueryParam(name = "kind")
    public String kind;

    @QueryParam(name = "status")
    public String status;

    @QueryParam(name = "userId")
    public String userId;

    @QueryParam(name = "sessionId")
    public String sessionId;

    @QueryParam(name = "onlyAbnormal")
    public Boolean onlyAbnormal;

    @QueryParam(name = "onlyOrphan")
    public Boolean onlyOrphan;

    @QueryParam(name = "onlyOom")
    public Boolean onlyOom;
}
