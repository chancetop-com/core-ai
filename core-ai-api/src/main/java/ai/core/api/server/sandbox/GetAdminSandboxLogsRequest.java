package ai.core.api.server.sandbox;

import core.framework.api.web.service.QueryParam;

/**
 * @author xander
 */
public class GetAdminSandboxLogsRequest {
    @QueryParam(name = "tailLines")
    public Integer tailLines;

    @QueryParam(name = "previous")
    public Boolean previous;
}
