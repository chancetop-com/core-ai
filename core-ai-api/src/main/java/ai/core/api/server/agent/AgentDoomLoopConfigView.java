package ai.core.api.server.agent;

import core.framework.api.json.Property;

/**
 * @author Lim Chen
 */
public class AgentDoomLoopConfigView {
    @Property(name = "enabled")
    public Boolean enabled;

    @Property(name = "window_size")
    public Integer windowSize;

    @Property(name = "threshold")
    public Integer threshold;
}
