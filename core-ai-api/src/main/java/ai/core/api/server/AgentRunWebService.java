package ai.core.api.server;

import ai.core.api.server.run.AgentCallRequest;
import ai.core.api.server.run.AgentCallResponse;
import ai.core.api.server.run.AgentRunDetailView;
import ai.core.api.server.run.LLMCallRequest;
import ai.core.api.server.run.LLMCallResponse;
import ai.core.api.server.run.ListRunsRequest;
import ai.core.api.server.run.ListRunsResponse;
import ai.core.api.server.run.TriggerRunByNameRequest;
import ai.core.api.server.run.TriggerRunRequest;
import ai.core.api.server.run.TriggerRunResponse;
import core.framework.api.http.HTTPStatus;
import core.framework.api.web.service.GET;
import core.framework.api.web.service.POST;
import core.framework.api.web.service.Path;
import core.framework.api.web.service.PathParam;
import core.framework.api.web.service.ResponseStatus;

/**
 * @author stephen
 */
public interface AgentRunWebService {
    @POST
    @Path("/api/runs/agent/:agentId/trigger")
    @ResponseStatus(HTTPStatus.ACCEPTED)
    TriggerRunResponse trigger(@PathParam("agentId") String agentId, TriggerRunRequest request);

    @POST
    @Path("/api/runs/agent/trigger-by-name")
    @ResponseStatus(HTTPStatus.ACCEPTED)
    TriggerRunResponse triggerByName(TriggerRunByNameRequest request);

    @GET
    @Path("/api/runs/agent/:agentId/list")
    ListRunsResponse listByAgent(@PathParam("agentId") String agentId, ListRunsRequest request);

    @GET
    @Path("/api/runs/:id")
    AgentRunDetailView get(@PathParam("id") String id);

    @POST
    @Path("/api/runs/:id/cancel")
    void cancel(@PathParam("id") String id);

    // admin-only: stops the agent run behind a trace (api / scheduled / webhook / workflow / manual trigger)
    @POST
    @Path("/api/traces/:traceId/stop")
    void stopByTrace(@PathParam("traceId") String traceId);

    @POST
    @Path("/api/llm/:id/call")
    LLMCallResponse llmCall(@PathParam("id") String id, LLMCallRequest request);

    @POST
    @Path("/api/agents/:id/call")
    AgentCallResponse call(@PathParam("id") String agentId, AgentCallRequest request);
}
