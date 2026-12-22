package ai.core.server.web;

import ai.core.api.server.AgentRunWebService;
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
import ai.core.server.agent.AgentNameResolutionService;
import ai.core.server.web.auth.AuthContext;
import ai.core.server.run.AgentRunService;
import ai.core.server.rbac.PermissionCodes;
import ai.core.server.rbac.PermissionsRequired;
import core.framework.inject.Inject;
import core.framework.log.ActionLogContext;
import core.framework.web.WebContext;

/**
 * @author stephen
 */
@PermissionsRequired(PermissionCodes.AGENT_VIEW)
public class AgentRunWebServiceImpl implements AgentRunWebService {
    @Inject
    WebContext webContext;
    @Inject
    AgentRunService agentRunService;
    @Inject
    AgentNameResolutionService agentNameResolutionService;

    @Override
    public TriggerRunResponse trigger(String agentId, TriggerRunRequest request) {
        var userId = AuthContext.userId(webContext);
        ActionLogContext.put("user_id", userId);
        ActionLogContext.put("agent_id", agentId);
        return agentRunService.trigger(agentId, request, userId);
    }

    @Override
    public TriggerRunResponse triggerByName(TriggerRunByNameRequest request) {
        var userId = AuthContext.userId(webContext);
        var rawName = request != null ? request.name : null;
        ActionLogContext.put("user_id", userId);
        ActionLogContext.put("requested_agent_name", rawName != null ? rawName.trim() : null);
        var agentId = agentNameResolutionService.resolve(rawName, userId);
        var triggerRequest = new TriggerRunRequest();
        if (request != null) {
            triggerRequest.input = request.input;
            triggerRequest.attachments = request.attachments;
            triggerRequest.runtimeVariables = request.runtimeVariables;
            triggerRequest.idempotencyKey = request.idempotencyKey;
        }
        ActionLogContext.put("agent_id", agentId);
        var response = agentRunService.trigger(agentId, triggerRequest, userId);
        ActionLogContext.put("run_id", response.runId);
        return response;
    }

    @Override
    public ListRunsResponse listByAgent(String agentId, ListRunsRequest request) {
        return agentRunService.listByAgent(agentId, request, AuthContext.userId(webContext));
    }

    @Override
    public AgentRunDetailView get(String id) {
        return agentRunService.get(id, AuthContext.userId(webContext));
    }

    @Override
    public LLMCallResponse llmCall(String id, LLMCallRequest request) {
        var userId = AuthContext.userId(webContext);
        ActionLogContext.put("user_id", userId);
        ActionLogContext.put("llm_call_id", id);
        return agentRunService.llmCall(id, request, userId);
    }

    @Override
    public AgentCallResponse call(String agentId, AgentCallRequest request) {
        var userId = AuthContext.userId(webContext);
        ActionLogContext.put("user_id", userId);
        ActionLogContext.put("agent_id", agentId);
        return agentRunService.call(agentId, request, userId);
    }

    @Override
    public void cancel(String id) {
        var userId = AuthContext.userId(webContext);
        ActionLogContext.put("user_id", userId);
        ActionLogContext.put("run_id", id);
        agentRunService.cancel(id, userId);
    }

    @Override
    @PermissionsRequired(PermissionCodes.TRACE_VIEW)
    public void stopByTrace(String traceId) {
        var userId = AuthContext.userId(webContext);
        ActionLogContext.put("user_id", userId);
        ActionLogContext.put("trace_id", traceId);
        agentRunService.stopByTrace(traceId, userId);
    }
}
