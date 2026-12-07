package ai.core.api.server.sandbox;

import core.framework.api.web.service.QueryParam;

/**
 * @author xander
 */
public class ListAdminSandboxEventsRequest {
    @QueryParam(name = "q")
    public String q;

    @QueryParam(name = "sandboxId")
    public String sandboxId;

    @QueryParam(name = "sessionId")
    public String sessionId;

    @QueryParam(name = "userId")
    public String userId;

    @QueryParam(name = "severity")
    public String severity;

    @QueryParam(name = "failureCode")
    public String failureCode;

    @QueryParam(name = "eventType")
    public String eventType;

    @QueryParam(name = "onlyFailures")
    public Boolean onlyFailures;

    @QueryParam(name = "hours")
    public Integer hours;

    @QueryParam(name = "limit")
    public Integer limit;

    @QueryParam(name = "offset")
    public Integer offset;
}
