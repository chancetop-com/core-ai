package ai.core.api.server.sandbox;

import core.framework.api.json.Property;

/**
 * @author xander
 */
public class PruneAdminSandboxesRequest {
    @Property(name = "dryRun")
    public Boolean dryRun;
}
