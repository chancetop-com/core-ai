package ai.core.api.server.gateway;

import core.framework.api.json.Property;

import java.util.List;

/**
 * Per-plane traffic routing rule exposed by the gateway routing policy API.
 *
 * @author stephen
 */
public class GatewayPlaneRuleView {
    @Property(name = "plane")
    public String plane;

    @Property(name = "primaryPools")
    public List<String> primaryPools;

    @Property(name = "overflowEnabled")
    public Boolean overflowEnabled;

    @Property(name = "overflowPools")
    public List<String> overflowPools;

    @Property(name = "overflowTrigger")
    public String overflowTrigger;

    @Property(name = "missingModelPolicy")
    public String missingModelPolicy;

    @Property(name = "messagesFallbackModelId")
    public String messagesFallbackModelId;

    @Property(name = "defaultChatModelId")
    public String defaultChatModelId;
}
