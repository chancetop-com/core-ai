package ai.core.api.server.gateway;

import core.framework.api.json.Property;

/**
 * How many overflows in the window were attributed to one fallback reason.
 *
 * @author stephen
 */
public class GatewayOverflowReasonCountView {
    @Property(name = "reason")
    public String reason;

    @Property(name = "count")
    public Long count;
}
