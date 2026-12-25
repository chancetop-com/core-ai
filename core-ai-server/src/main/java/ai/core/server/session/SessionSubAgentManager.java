package ai.core.server.session;

import ai.core.agent.Agent;
import ai.core.agent.ExecutionContext;
import ai.core.agent.lifecycle.AbstractLifecycle;
import ai.core.api.server.session.SessionConfig;
import ai.core.server.agent.SubAgentAssembler;
import ai.core.server.domain.AgentDefinition;
import ai.core.server.util.IdLists;
import ai.core.prompt.PromptInject;
import ai.core.session.InProcessAgentSession;
import ai.core.tool.ToolCall;
import ai.core.tool.registry.ListToolProvider;
import ai.core.tool.registry.ToolRegistry;
import ai.core.tool.registry.ToolRegistryFactory;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;

/**
 * Session-side orchestration around sub-agents: loading them as session tools and tracking loaded ids.
 * The actual sub-agent build (tools + skills) is delegated to {@link SubAgentAssembler}, shared with the run path.
 *
 * @author stephen
 */
public class SessionSubAgentManager {

    public static ToolRegistry toolsToRegistry(List<ToolCall> tools) {
        var registry = ToolRegistryFactory.createEmpty();
        if (tools != null && !tools.isEmpty()) {
            registry.registerProvider(new ListToolProvider("session-tools", tools));
        }
        return registry;
    }

    /** Channel sessions tell the agent which channel it is answering, both at creation and after a rebuild. */
    public static PromptInject channelInject(SessionConfig config) {
        if (config == null || config.channelType == null || config.channelType.isBlank()) return null;
        return () -> "You are communicating with the user through the " + config.channelType + " channel."
                + SessionNoticePrompt.CHANNEL_RULES;
    }

    private final ChatMessageService chatMessageService;
    private final SubAgentAssembler subAgentAssembler;

    public SessionSubAgentManager(ChatMessageService chatMessageService, SubAgentAssembler subAgentAssembler) {
        this.chatMessageService = chatMessageService;
        this.subAgentAssembler = subAgentAssembler;
    }

    public List<String> loadSubAgents(InProcessAgentSession session, List<AgentDefinition> definitions) {
        return loadSubAgents(session, definitions, null);
    }

    public List<String> loadSubAgents(InProcessAgentSession session, List<AgentDefinition> definitions,
                                      String callerUserId) {
        var names = applySubAgentsToSession(session, definitions, callerUserId);
        var ids = definitions.stream().map(d -> d.id).toList();
        chatMessageService.addLoadedSubAgentIds(session.id(), ids);
        return names;
    }

    public List<String> loadSubAgentsFromDefinition(InProcessAgentSession session, AgentDefinition definition) {
        return loadSubAgentsFromDefinition(session, definition, null);
    }

    public List<String> loadSubAgentsFromDefinition(InProcessAgentSession session, AgentDefinition definition,
                                                    String callerUserId) {
        var subAgentIds = definition.publishedConfig != null
                ? definition.publishedConfig.subAgentIds : definition.subAgentIds;
        var subAgentDispatchIds = definition.publishedConfig != null
                ? definition.publishedConfig.subAgentDispatchIds : definition.subAgentDispatchIds;
        var cleanSubAgentIds = IdLists.clean(subAgentIds);
        var cleanDispatchIds = IdLists.cleanSubset(subAgentDispatchIds, cleanSubAgentIds);
        List<? extends ToolCall> tools = cleanDispatchIds.isEmpty()
                ? subAgentAssembler.assemble(cleanSubAgentIds, session.id(), callerUserId)
                : subAgentAssembler.assembleForSession(definition, cleanSubAgentIds, cleanDispatchIds,
                session.id(), callerUserId);
        var names = new ArrayList<String>();
        for (var tool : tools) {
            session.loadTools(List.of(tool));
            names.add(tool.getName());
        }
        chatMessageService.addLoadedSubAgentIds(session.id(), cleanSubAgentIds);
        return names;
    }

    List<String> applySubAgentsToSession(InProcessAgentSession session, List<AgentDefinition> definitions) {
        return applySubAgentsToSession(session, definitions, null);
    }

    List<String> applySubAgentsToSession(InProcessAgentSession session, List<AgentDefinition> definitions,
                                         String callerUserId) {
        return applySubAgentsToSession(session, null, definitions, List.of(), callerUserId);
    }

    List<String> applySubAgentsToSession(InProcessAgentSession session, AgentDefinition parentDefinition,
                                         List<AgentDefinition> definitions, List<String> dispatchIds,
                                         String callerUserId) {
        var dispatchSet = new HashSet<>(IdLists.clean(dispatchIds));
        var names = new ArrayList<String>();
        for (var definition : definitions) {
            List<ToolCall> tools;
            if (dispatchSet.contains(definition.id)) {
                tools = List.of(subAgentAssembler.consultSubAgentTool(definition, callerUserId),
                        subAgentAssembler.dispatchSubAgentTool(parentDefinition, definition, callerUserId));
            } else {
                tools = List.of(subAgentAssembler.lazySubAgentTool(definition, session.id(), callerUserId));
            }
            session.loadTools(tools);
            for (var tool : tools) {
                names.add(tool.getName());
            }
        }
        return names;
    }

    public List<ToolCall> resolveTools(AgentDefinition definition) {
        return subAgentAssembler.resolveTools(definition, null);
    }

    public List<ToolCall> resolveTools(AgentDefinition definition, String sessionId) {
        return subAgentAssembler.resolveTools(definition, sessionId);
    }

    public ToolRegistry resolveToolsToRegistry(AgentDefinition definition, String sessionId) {
        return resolveToolsToRegistry(definition, sessionId, null);
    }

    public ToolRegistry resolveToolsToRegistry(AgentDefinition definition, String sessionId, String callerUserId) {
        return subAgentAssembler.resolveToolsToRegistry(definition, sessionId, callerUserId);
    }

    public ToolRegistry resolveTopLevelToolsToRegistry(AgentDefinition definition, String sessionId,
                                                       String callerUserId) {
        return subAgentAssembler.resolveTopLevelToolsToRegistry(definition, sessionId, callerUserId);
    }

    public SessionConfig toSessionConfig(AgentDefinition definition) {
        return subAgentAssembler.toSessionConfig(definition);
    }

    public Agent buildAgent(BuildAgentParams params) {
        var bc = new SubAgentAssembler.BuildAgentConfig(params.config, params.toolRegistry, params.context,
                params.agentName, params.extraSystemVars, params.agentId, params.extraLifecycles, params.memoryInject,
                params.channelInject);
        return subAgentAssembler.buildAgent(bc);
    }

    public record BuildAgentParams(SessionConfig config, ToolRegistry toolRegistry, ExecutionContext context,
                                    String agentName, Map<String, Object> extraSystemVars, String agentId,
                                    List<AbstractLifecycle> extraLifecycles, PromptInject memoryInject,
                                    PromptInject channelInject) {
    }
}
