package ai.core.api.server.async;

import core.framework.api.web.service.QueryParam;

/**
 * Query filters for listing asynchronous invocations.
 *
 * @author xander
 */
public class ListAsyncRunsRequest {
    @QueryParam(name = "correlation_id")
    public String correlationId;

    @QueryParam(name = "status")
    public String status;

    @QueryParam(name = "limit")
    public Integer limit;
}
