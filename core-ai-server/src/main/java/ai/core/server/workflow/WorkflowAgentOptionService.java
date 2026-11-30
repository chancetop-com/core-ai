package ai.core.server.workflow;

import ai.core.server.agent.AgentDefinitionStore;

import ai.core.api.server.workflow.ListWorkflowAgentOptionsRequest;
import ai.core.api.server.workflow.ListWorkflowAgentOptionsResponse;
import ai.core.api.server.workflow.WorkflowAgentOptionView;
import ai.core.server.agent.AgentDefinitionQuery;
import ai.core.server.agent.AgentNameKey;
import ai.core.server.domain.AgentDefinition;
import ai.core.server.domain.DefinitionType;
import core.framework.inject.Inject;
import core.framework.web.exception.BadRequestException;

/**
 * @author Xander
 */
public class WorkflowAgentOptionService {
    private static final int DEFAULT_LIMIT = 20;
    private static final int MAX_LIMIT = 50;

    static WorkflowAgentOptionView toView(AgentDefinition agent, String userId) {
        var view = new WorkflowAgentOptionView();
        view.id = agent.id;
        view.name = agent.name;
        view.type = agent.type.name();
        view.status = agent.status.name();
        view.ownership = Boolean.TRUE.equals(agent.systemDefault)
            ? "SYSTEM"
            : userId.equals(agent.userId) ? "MINE" : "SHARED";
        view.updatedAt = agent.updatedAt;
        return view;
    }

    @Inject
    AgentDefinitionStore agentDefinitionStore;

    public ListWorkflowAgentOptionsResponse list(String userId, ListWorkflowAgentOptionsRequest request) {
        if (request == null) throw new BadRequestException("invalid scope: null");
        var scope = scope(request.scope);
        var type = type(request.type);
        int page = request.page == null ? 1 : Math.max(1, request.page);
        int limit = request.limit == null ? DEFAULT_LIMIT : Math.min(MAX_LIMIT, Math.max(1, request.limit));
        long offset = ((long) page - 1) * limit;
        if (offset > Integer.MAX_VALUE) {
            throw new BadRequestException("page offset exceeds supported range");
        }

        var query = new AgentDefinitionQuery();
        query.scope = "mine".equals(scope) ? AgentDefinitionQuery.Scope.WORKFLOW_MINE : AgentDefinitionQuery.Scope.WORKFLOW_SHARED;
        query.userId = userId;
        query.type = type.name();
        query.nameKeyPrefix = AgentNameKey.normalize(request.query);
        query.sortField = "name_key";
        query.ascending = true;
        query.offset = (int) offset;
        query.limit = limit;

        var response = new ListWorkflowAgentOptionsResponse();
        response.items = agentDefinitionStore.find(query).stream()
            .filter(agent -> canList(agent, scope, type, userId))
            .map(agent -> toView(agent, userId))
            .toList();
        response.total = agentDefinitionStore.count(query);
        response.page = page;
        response.limit = limit;
        response.selected = selected(request.selectedId, type, userId);
        return response;
    }

    private boolean canList(AgentDefinition agent, String scope, DefinitionType type, String userId) {
        if (agent == null || agent.type != type || userId == null) return false;
        return switch (scope) {
            case "mine" -> WorkflowAgentAccessPolicy.isOwnedEditable(agent, userId);
            case "shared" -> WorkflowAgentAccessPolicy.hasUsablePublishedConfig(agent)
                             && (Boolean.TRUE.equals(agent.systemDefault) || !userId.equals(agent.userId));
            default -> false;
        };
    }

    private WorkflowAgentOptionView selected(String selectedId, DefinitionType type, String userId) {
        if (selectedId == null || selectedId.isBlank()) return null;
        return agentDefinitionStore.get(selectedId)
            .filter(agent -> agent.type == type)
            .filter(agent -> WorkflowAgentAccessPolicy.canReference(agent, userId))
            .map(agent -> toView(agent, userId))
            .orElse(null);
    }

    private String scope(String scope) {
        if ("mine".equals(scope) || "shared".equals(scope)) return scope;
        throw new BadRequestException("invalid scope: " + scope);
    }

    private DefinitionType type(String type) {
        if (type == null) throw new BadRequestException("invalid type: null");
        try {
            return DefinitionType.valueOf(type);
        } catch (IllegalArgumentException e) {
            throw new BadRequestException("invalid type: " + type, "BAD_REQUEST", e);
        }
    }
}
