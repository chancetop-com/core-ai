package ai.core.api.server.gateway;

import core.framework.api.web.service.QueryParam;

/**
 * Window for the overflow statistics query. Defaults to the last hour; clamped to a day.
 *
 * @author stephen
 */
public class GatewayOverflowStatsRequest {
    @QueryParam(name = "windowMinutes")
    public Integer windowMinutes;
}
