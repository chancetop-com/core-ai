package ai.core.server.web;

import ai.core.api.server.session.CreateSessionRequest;
import ai.core.api.server.session.IdName;
import ai.core.server.agent.AgentDefinitionService;
import ai.core.server.domain.ToolRef;
import ai.core.server.domain.ToolSourceType;
import ai.core.server.session.AgentSessionManager;
import ai.core.server.session.SessionState;
import ai.core.server.skill.SkillService;
import ai.core.server.tool.LoadedToolRefNames;
import ai.core.server.tool.ToolRegistryService;
import ai.core.server.util.IdLists;
import core.framework.inject.Inject;
import core.framework.util.Strings;
import core.framework.web.WebContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;

/**
 * @author stephen
 */
public class SessionCreateHelper {
    private static final Logger LOGGER = LoggerFactory.getLogger(SessionCreateHelper.class);
    private static final String SESSION_STATE_KEY = "agent-session-state";

    @Inject
    WebContext webContext;
    @Inject
    AgentSessionManager sessionManager;
    @Inject
    AgentDefinitionService agentDefinitionService;
    @Inject
    ToolRegistryService toolRegistryService;
    @Inject
    SkillService skillService;

    String createSessionFromAgent(String agentId, SessionState state, String userId,
                                  List<IdName> loadedSubAgents, List<IdName> loadedSkills) {
        return createSessionFromAgent(agentId, state, userId, loadedSubAgents, loadedSkills, null);
    }

    String createSessionFromAgent(String agentId, SessionState state, String userId,
                                  List<IdName> loadedSubAgents, List<IdName> loadedSkills, String apiKeyId) {
        var agent = agentDefinitionService.getEntity(agentId);
        var source = state.source != null && !state.source.isBlank() ? state.source : apiKeyId != null ? "api" : "chat";
        var result = sessionManager.createSessionFromAgent(agent, state.config, userId, source, apiKeyId);
        state.fromAgent = true;
        state.agentConfig = buildAgentConfigSnapshot(result.executableDefinition());
        state.agentSnapshotSecurityVersion = SessionState.CURRENT_AGENT_SNAPSHOT_SECURITY_VERSION;
        state.sandboxBindingSecurityVersion = SessionState.CURRENT_SANDBOX_BINDING_SECURITY_VERSION;
        if (result.loadedSubAgentIds() != null && !result.loadedSubAgentIds().isEmpty()) {
            for (var id : result.loadedSubAgentIds()) {
                String name = resolveAgentName(id);
                var v = new IdName();
                v.id = id;
                v.name = name;
                loadedSubAgents.add(v);
            }
        }
        if (result.loadedSkillIds() != null && !result.loadedSkillIds().isEmpty()) {
            var skillNames = resolveSkillNames(result.loadedSkillIds());
            for (var id : result.loadedSkillIds()) {
                var v = new IdName();
                v.id = id;
                v.name = skillNames.getOrDefault(id, id);
                loadedSkills.add(v);
            }
        }
        return result.sessionId();
    }

    SessionState.AgentConfigSnapshot buildAgentConfigSnapshot(ai.core.server.domain.AgentDefinition agent) {
        var published = agent.publishedConfig;
        var snapshot = new SessionState.AgentConfigSnapshot();
        snapshot.agentId = agent.id;
        snapshot.agentName = agent.name;
        snapshot.systemPrompt = published != null ? published.systemPrompt : agent.systemPrompt;
        var systemPromptId = published != null ? published.systemPromptId : agent.systemPromptId;
        snapshot.systemPromptId = Strings.isBlank(systemPromptId) ? null : systemPromptId;
        snapshot.model = published != null ? published.model : agent.model;
        snapshot.temperature = published != null ? published.temperature : agent.temperature;
        snapshot.thinkingEffort = published != null ? published.thinkingEffort : agent.thinkingEffort;
        snapshot.maxTurns = published != null ? published.maxTurns : agent.maxTurns;
        snapshot.inputTemplate = published != null ? published.inputTemplate : agent.inputTemplate;
        snapshot.variables = published != null ? published.variables : agent.variables;
        snapshot.tools = published != null ? published.tools : agent.tools;
        snapshot.skillIds = published != null ? published.skillIds : agent.skillIds;
        snapshot.datasetConfig = published != null ? published.datasetConfig : agent.datasetConfig;
        snapshot.knowledgeConfig = published != null ? published.knowledgeConfig : agent.knowledgeConfig;
        snapshot.sandboxConfig = published != null ? published.sandboxConfig : agent.sandboxConfig;
        return snapshot;
    }

    List<IdName> loadToolsOnSessionCreate(String sessionId, CreateSessionRequest request, String callerUserId) {
        if (request.tools == null || request.tools.isEmpty()) return null;

        var toolRefs = request.tools.stream()
                .filter(v -> v != null && v.id != null)
                .map(v -> {
                    var ref = new ToolRef();
                    ref.id = v.id;
                    ref.type = v.type != null ? ToolSourceType.valueOf(v.type) : null;
                    ref.source = v.source;
                    if (ref.type == null) ref.inferTypeFromId();
                    return ref;
                }).toList();

        if (toolRefs.isEmpty()) return null;

        var loadedRefs = sessionManager.loadToolRefs(sessionId, toolRefs, callerUserId);
        return LoadedToolRefNames.toIdNames(loadedRefs, toolRegistryService);
    }

    List<IdName> loadSkillsOnSessionCreate(String sessionId, CreateSessionRequest request,
                                           String callerUserId) {
        var cleanSkillIds = IdLists.clean(request.skillIds);
        if (cleanSkillIds.isEmpty()) return null;
        var names = sessionManager.loadSkills(sessionId, cleanSkillIds, callerUserId);
        var result = new ArrayList<IdName>(cleanSkillIds.size());
        for (int i = 0; i < cleanSkillIds.size() && i < names.size(); i++) {
            var v = new IdName();
            v.id = cleanSkillIds.get(i);
            v.name = names.get(i);
            result.add(v);
        }
        return result;
    }

    void loadExtraSubAgentsOnSessionCreate(String sessionId, CreateSessionRequest request,
                                           List<IdName> loadedSubAgents, String callerUserId) {
        var cleanSubAgentIds = IdLists.clean(request.subAgentIds);
        if (cleanSubAgentIds.isEmpty()) return;
        var definitions = cleanSubAgentIds.stream()
                .map(id -> {
                    try {
                        return agentDefinitionService.getEntity(id);
                    } catch (Exception e) {
                        LOGGER.warn("extra subagent not found, id={}", id);
                        return null;
                    }
                })
                .filter(def -> def != null)
                .toList();
        if (definitions.isEmpty()) return;
        var names = sessionManager.loadSubAgents(sessionId, definitions, callerUserId);
        for (int i = 0; i < definitions.size() && i < names.size(); i++) {
            var v = new IdName();
            v.id = definitions.get(i).id;
            v.name = names.get(i);
            loadedSubAgents.add(v);
        }
    }

    private Map<String, String> resolveSkillNames(List<String> ids) {
        try {
            return skillService.batchResolve(new HashSet<>(ids));
        } catch (Exception e) {
            return Map.of();
        }
    }

    String resolveAgentName(String id) {
        try {
            return agentDefinitionService.getEntity(id).name;
        } catch (Exception e) {
            return id;
        }
    }

    void saveSessionState(String sessionId, SessionState state) {
        var httpSession = webContext.request().session();
        httpSession.set(SESSION_STATE_KEY + ":" + sessionId, state.toJson());
    }
}
