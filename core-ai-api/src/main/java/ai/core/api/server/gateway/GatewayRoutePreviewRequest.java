package ai.core.api.server.gateway;

import core.framework.api.web.service.QueryParam;

/**
 * Route preview input: which plane, model and endpoint to plan for.
 *
 * @author stephen
 */
public class GatewayRoutePreviewRequest {
    @QueryParam(name = "plane")
    public String plane;

    @QueryParam(name = "model")
    public String model;

    /** chat.completions, responses or messages. */
    @QueryParam(name = "endpoint")
    public String endpoint;

    /**
     * Whether overflow candidates are included. Defaults to true; false previews what the plan looks like
     * while the circuit breaker is open or overflow is switched off.
     */
    @QueryParam(name = "overflowAllowed")
    public Boolean overflowAllowed;
}
