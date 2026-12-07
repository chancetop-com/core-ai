package ai.core.api.server.gateway;

import core.framework.api.web.service.QueryParam;

/**
 * Plane filter for the available-model catalog. Defaults to the agent plane; "all" returns every
 * registered model for administrative views.
 *
 * @author stephen
 */
public class ListGatewayAvailableModelsRequest {
    @QueryParam(name = "plane")
    public String plane;
}
