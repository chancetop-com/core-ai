package ai.core.api.server.sandbox;

import core.framework.api.json.Property;

/**
 * @author xander
 */
public class AdminSandboxLogsView {
    @Property(name = "sandboxId")
    public String sandboxId;

    @Property(name = "podName")
    public String podName;

    @Property(name = "previous")
    public Boolean previous;

    @Property(name = "logs")
    public String logs;
}
