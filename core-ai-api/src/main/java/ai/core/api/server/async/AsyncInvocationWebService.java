package ai.core.api.server.async;

import core.framework.api.http.HTTPStatus;
import core.framework.api.web.service.GET;
import core.framework.api.web.service.POST;
import core.framework.api.web.service.Path;
import core.framework.api.web.service.PathParam;
import core.framework.api.web.service.ResponseStatus;

/**
 * Durable asynchronous invocation API supporting published AGENT and LLM_CALL definitions with
 * idempotency, cross-pod cancel, and optional Kafka result notifications.
 *
 * @author xander
 */
public interface AsyncInvocationWebService {
    @POST
    @Path("/api/async/v1/runs")
    @ResponseStatus(HTTPStatus.ACCEPTED)
    AsyncInvocationAcceptedResponse submit(AsyncInvocationRequest request);

    @GET
    @Path("/api/async/v1/runs")
    ListAsyncRunsResponse list(ListAsyncRunsRequest request);

    @GET
    @Path("/api/async/v1/runs/:runId")
    AsyncRunView getByRunId(@PathParam("runId") String runId);

    @GET
    @Path("/api/async/v1/requests/:requestId")
    AsyncRunView getByRequestId(@PathParam("requestId") String requestId);

    @POST
    @Path("/api/async/v1/runs/:runId/cancel")
    @ResponseStatus(HTTPStatus.ACCEPTED)
    AsyncRunView cancel(@PathParam("runId") String runId);
}
