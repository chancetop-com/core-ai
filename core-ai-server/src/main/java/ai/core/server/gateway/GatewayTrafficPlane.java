package ai.core.server.gateway;

import ai.core.api.server.gateway.GatewayRoutingConstants;
import core.framework.web.exception.BadRequestException;

import java.util.Locale;

import static ai.core.server.gateway.GatewaySupport.trimToNull;

/**
 * Execution traffic plane separating external developer gateway traffic from server-side agents.
 *
 * @author stephen
 */
public enum GatewayTrafficPlane {
    EXTERNAL(GatewayRoutingConstants.PLANE_EXTERNAL),
    AGENT(GatewayRoutingConstants.PLANE_AGENT);

    public static GatewayTrafficPlane parse(String value) {
        var trimmed = trimToNull(value);
        if (trimmed == null) throw new BadRequestException("traffic plane is required");
        var normalized = trimmed.toLowerCase(Locale.ROOT);
        return switch (normalized) {
            case GatewayRoutingConstants.PLANE_EXTERNAL -> EXTERNAL;
            case GatewayRoutingConstants.PLANE_AGENT -> AGENT;
            default -> throw new BadRequestException("unsupported traffic plane: " + value + " (allowed: external, agent)");
        };
    }

    private final String wireName;

    GatewayTrafficPlane(String wireName) {
        this.wireName = wireName;
    }

    public String wireName() {
        return wireName;
    }
}
