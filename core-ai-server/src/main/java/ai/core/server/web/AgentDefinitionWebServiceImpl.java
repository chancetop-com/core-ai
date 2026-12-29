package ai.core.server.web;

import ai.core.api.server.AgentDefinitionWebService;
import ai.core.api.server.agent.AgentDefinitionView;
import ai.core.api.server.agent.AgentQualityReportView;
import ai.core.api.server.agent.AgentQualityRunListResponse;
import ai.core.api.server.agent.ConvertJavaToSchemaRequest;
import ai.core.api.server.agent.ConvertJavaToSchemaResponse;
import ai.core.api.server.agent.CreateAgentRequest;
import ai.core.api.server.agent.ExportAgentResponse;
import ai.core.api.server.agent.ImportAgentRequest;
import ai.core.api.server.agent.ImportAgentResponse;
import ai.core.api.server.agent.ListAgentsRequest;
import ai.core.api.server.agent.ListAgentsResponse;
import ai.core.api.server.agent.UpdateAgentRequest;
import ai.core.api.server.utils.GenerateRequest;
import ai.core.api.server.utils.GenerateResponse;
import ai.core.server.agent.AgentDefinitionService;
import ai.core.server.agent.AgentPortService;
import ai.core.server.agent.AgentQualityHistoryService;
import ai.core.server.agent.GenerateService;
import ai.core.server.agent.JavaToSchemaService;
import ai.core.server.rbac.PermissionCodes;
import ai.core.server.rbac.PermissionsRequired;
import ai.core.server.web.auth.AuthContext;
import core.framework.inject.Inject;
import core.framework.log.ActionLogContext;
import core.framework.web.WebContext;
import core.framework.web.exception.BadRequestException;

/**
 * @author stephen
 */
public class AgentDefinitionWebServiceImpl implements AgentDefinitionWebService {
    @Inject
    WebContext webContext;
    @Inject
    AgentDefinitionService agentDefinitionService;
    @Inject
    AgentPortService agentPortService;
    @Inject
    AgentQualityHistoryService agentQualityHistoryService;
    @Inject
    JavaToSchemaService javaToSchemaService;
    @Inject
    GenerateService generateService;

    @Override
    @PermissionsRequired(PermissionCodes.AGENT_MANAGE)
    public AgentDefinitionView create(CreateAgentRequest request) {
        var userId = AuthContext.userId(webContext);
        ActionLogContext.put("user_id", userId);
        return agentDefinitionService.create(request, userId);
    }

    @Override
    @PermissionsRequired(PermissionCodes.AGENT_VIEW)
    public ListAgentsResponse list(ListAgentsRequest request) {
        var userId = AuthContext.userId(webContext);
        return agentDefinitionService.list(userId, request);
    }

    @Override
    @PermissionsRequired(PermissionCodes.AGENT_VIEW)
    public ListAgentsResponse favorites() {
        var userId = AuthContext.userId(webContext);
        return agentDefinitionService.favorites(userId);
    }

    @Override
    @PermissionsRequired(PermissionCodes.AGENT_VIEW)
    public void favorite(String id) {
        var userId = AuthContext.userId(webContext);
        agentDefinitionService.favorite(id, userId);
    }

    @Override
    @PermissionsRequired(PermissionCodes.AGENT_VIEW)
    public void unfavorite(String id) {
        var userId = AuthContext.userId(webContext);
        agentDefinitionService.unfavorite(id, userId);
    }

    @Override
    @PermissionsRequired(PermissionCodes.AGENT_VIEW)
    public AgentDefinitionView get(String id) {
        return agentDefinitionService.get(id, AuthContext.userId(webContext));
    }

    @Override
    @PermissionsRequired(PermissionCodes.AGENT_VIEW)
    public ExportAgentResponse export(String id) {
        return agentPortService.export(id);
    }

    @Override
    @PermissionsRequired(PermissionCodes.AGENT_MANAGE)
    public ImportAgentResponse importAgent(ImportAgentRequest request) {
        var userId = AuthContext.userId(webContext);
        ActionLogContext.put("user_id", userId);
        return agentPortService.importAgent(request.content, request.name, Boolean.TRUE.equals(request.preview), userId);
    }

    @Override
    @PermissionsRequired(PermissionCodes.AGENT_VIEW)
    public AgentDefinitionView getByName(String name) {
        var userId = AuthContext.userId(webContext);
        ActionLogContext.put("user_id", userId);
        ActionLogContext.put("requested_agent_name", name != null ? name.trim() : null);
        return agentDefinitionService.getByName(name, userId);
    }

    @Override
    @PermissionsRequired(PermissionCodes.AGENT_MANAGE)
    public AgentDefinitionView update(String id, UpdateAgentRequest request) {
        var userId = AuthContext.userId(webContext);
        ActionLogContext.put("user_id", userId);
        return agentDefinitionService.update(id, request, userId, expectedRevision());
    }

    @Override
    @PermissionsRequired(PermissionCodes.AGENT_MANAGE)
    public AgentDefinitionView publish(String id) {
        var userId = AuthContext.userId(webContext);
        ActionLogContext.put("user_id", userId);
        var options = new ai.core.server.agent.PublishOptions(expectedRevision(), idempotencyKey());
        var outcome = agentDefinitionService.publishWithOutcome(id, userId, options);
        ai.core.server.quality.QualityHeaders.put(webContext, outcome.runId(), outcome.gateResult(), outcome.warnCount());
        return outcome.view();
    }

    @Override
    @PermissionsRequired(PermissionCodes.AGENT_MANAGE)
    public AgentQualityReportView checkQuality(String id) {
        var userId = AuthContext.userId(webContext);
        ActionLogContext.put("user_id", userId);
        return agentDefinitionService.checkQuality(id, userId, idempotencyKey());
    }

    @Override
    @PermissionsRequired(PermissionCodes.AGENT_VIEW)
    public AgentQualityRunListResponse qualityRuns(String id) {
        return agentQualityHistoryService.runs(id, AuthContext.userId(webContext));
    }

    @Override
    @PermissionsRequired(PermissionCodes.AGENT_VIEW)
    public AgentQualityReportView qualityReport(String id, String runId) {
        return agentDefinitionService.qualityReport(id, runId, AuthContext.userId(webContext));
    }

    private Integer expectedRevision() {
        return webContext.request().header("If-Match").map(this::parseRevision).orElse(null);
    }

    private Integer parseRevision(String value) {
        var text = value.replace("\"", "").replace("W/", "").trim();
        try {
            return Integer.valueOf(text);
        } catch (NumberFormatException e) {
            throw new BadRequestException("invalid If-Match revision: " + value, "BAD_REQUEST", e);
        }
    }

    private String idempotencyKey() {
        return webContext.request().header("Idempotency-Key").orElse(null);
    }

//    @Override
//    public AgentDefinitionView createFromSession(CreateAgentFromSessionRequest request) {
//        var userId = AuthContext.userId(webContext);
//        ActionLogContext.put("user_id", userId);
//        return agentDefinitionService.createFromSession(request, userId);
//    }

    @Override
    @PermissionsRequired(PermissionCodes.AGENT_MANAGE)
    public void delete(String id) {
        var userId = AuthContext.userId(webContext);
        ActionLogContext.put("user_id", userId);
        agentDefinitionService.delete(id, userId);
    }

    @Override
    @PermissionsRequired(PermissionCodes.AGENT_MANAGE)
    public ConvertJavaToSchemaResponse convertJavaToSchema(ConvertJavaToSchemaRequest request) {
        return javaToSchemaService.convert(request.javaCode);
    }

    @Override
    @PermissionsRequired(PermissionCodes.AGENT_MANAGE)
    public GenerateResponse generate(GenerateRequest request) {
        return generateService.generate(request);
    }
}
