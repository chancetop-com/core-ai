package ai.core.api.server.sandbox;

import core.framework.api.web.service.QueryParam;

/**
 * @author xander
 */
public class DeleteAdminSandboxRequest {
    @QueryParam(name = "snapshotBeforeDelete")
    public Boolean snapshotBeforeDelete;

    @QueryParam(name = "force")
    public Boolean force;
}
