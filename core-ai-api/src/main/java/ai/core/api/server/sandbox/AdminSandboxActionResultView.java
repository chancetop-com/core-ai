package ai.core.api.server.sandbox;

import core.framework.api.json.Property;

/**
 * @author xander
 */
public class AdminSandboxActionResultView {
    @Property(name = "success")
    public Boolean success;

    @Property(name = "message")
    public String message;

    @Property(name = "sandboxId")
    public String sandboxId;

    @Property(name = "snapshotId")
    public String snapshotId;

    @Property(name = "shutdownTime")
    public String shutdownTime;
}
