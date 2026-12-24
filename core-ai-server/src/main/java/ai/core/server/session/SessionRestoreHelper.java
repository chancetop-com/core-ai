package ai.core.server.session;

import ai.core.agent.Agent;
import ai.core.llm.domain.Message;
import ai.core.llm.domain.RoleType;
import ai.core.server.agent.AgentDefinitionStore;
import ai.core.server.session.context.SessionContextService;
import ai.core.server.tool.ToolRegistryService;
import ai.core.server.util.IdLists;
import ai.core.session.InProcessAgentSession;
import ai.core.session.context.SessionContextProjector;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Rehydrates a rebuilt session from the persisted session state: the display history handed back to the agent
 * plus the tools, skills and sub-agents the user loaded dynamically during the original conversation.
 *
 * @author stephen
 */
class SessionRestoreHelper {
    private static final Logger LOGGER = LoggerFactory.getLogger(SessionRestoreHelper.class);

    private final ChatMessageService chatMessageService;
    private final ToolRegistryService toolRegistryService;
    private final SessionSkillManager skillManager;
    private final SessionSubAgentManager subAgentManager;
    private final AgentDefinitionStore agentDefinitionStore;
    private SessionContextService sessionContextService;

    SessionRestoreHelper(ChatMessageService chatMessageService, ToolRegistryService toolRegistryService,
                         SessionSkillManager skillManager, SessionSubAgentManager subAgentManager,
                         AgentDefinitionStore agentDefinitionStore) {
        this.chatMessageService = chatMessageService;
        this.toolRegistryService = toolRegistryService;
        this.skillManager = skillManager;
        this.subAgentManager = subAgentManager;
        this.agentDefinitionStore = agentDefinitionStore;
    }

    void setSessionContextService(SessionContextService sessionContextService) {
        this.sessionContextService = sessionContextService;
    }

    void restoreDynamicallyLoaded(SessionState state, String sessionId, InProcessAgentSession session,
                                  String callerUserId) {
        if (state == null) return;
        if (state.tools != null && !state.tools.isEmpty()) {
            try {
                LOGGER.info("restore tools: {} ref(s) to resolve for session {}, refs={}", state.tools.size(), sessionId, state.tools);
                var resolved = toolRegistryService.resolveToolRefs(state.tools, sessionId, callerUserId);
                if (!resolved.isEmpty()) {
                    session.loadTools(resolved);
                    LOGGER.info("restored {} dynamically loaded tools for session {}", resolved.size(), sessionId);
                } else {
                    LOGGER.warn("restore tools: resolution returned empty for {} ref(s), sessionId={}, refs={}", state.tools.size(), sessionId, state.tools);
                }
            } catch (Exception e) {
                LOGGER.warn("failed to restore dynamically loaded tools, sessionId={}", sessionId, e);
            }
        }
        if (state.skillIds != null && !state.skillIds.isEmpty()) {
            try {
                skillManager.applyCallerSkillsToSession(session, state.skillIds, callerUserId);
                LOGGER.info("restored {} dynamically loaded skills for session {}", state.skillIds.size(), sessionId);
            } catch (Exception e) {
                LOGGER.warn("failed to restore dynamically loaded skills, sessionId={}", sessionId, e);
            }
        }
        if (state.subAgentIds != null && !state.subAgentIds.isEmpty()) {
            restoreSubAgents(state, sessionId, session, callerUserId);
        }
    }

    private void restoreSubAgents(SessionState state, String sessionId, InProcessAgentSession session,
                                  String callerUserId) {
        try {
            var definitions = IdLists.clean(state.subAgentIds).stream()
                    .map(id -> agentDefinitionStore.get(id).orElse(null))
                    .filter(def -> def != null)
                    .toList();
            if (definitions.isEmpty()) return;
            if (state.subAgentDispatchIds != null && !state.subAgentDispatchIds.isEmpty()) {
                var parentDef = state.agentConfig != null && state.agentConfig.agentId != null
                        ? agentDefinitionStore.get(state.agentConfig.agentId).orElse(null) : null;
                subAgentManager.applySubAgentsToSession(session, parentDef, definitions,
                        state.subAgentDispatchIds, callerUserId);
            } else {
                subAgentManager.applySubAgentsToSession(session, definitions, callerUserId);
            }
            LOGGER.info("restored {} dynamically loaded sub-agents for session {}", definitions.size(), sessionId);
        } catch (Exception e) {
            LOGGER.warn("failed to restore dynamically loaded sub-agents, sessionId={}", sessionId, e);
        }
    }

    Optional<List<SessionContextProjector.ProjectedMessage>> restoreAgentHistory(Agent agent, String sessionId) {
        if (sessionContextService != null && sessionContextService.hasStructuredContext(sessionId)) {
            try {
                return sessionContextService.restoreHistory(agent, sessionId);
            } catch (RuntimeException e) {
                LOGGER.error("failed to restore structured session context, aborting rebuild, sessionId={}", sessionId, e);
                throw e;
            }
        }
        try {
            var records = chatMessageService.history(sessionId);
            if (records.isEmpty()) return Optional.empty();
            List<Message> restored = new ArrayList<>(records.size());
            for (var record : records) {
                if (record.content == null || record.content.isBlank()) continue;
                var role = "user".equals(record.role) ? RoleType.USER : RoleType.ASSISTANT;
                restored.add(Message.of(role, record.content));
            }
            if (!restored.isEmpty()) {
                agent.restoreHistory(restored);
                LOGGER.info("restored {} historical messages for session {}", restored.size(), sessionId);
            }
        } catch (Exception e) {
            LOGGER.warn("failed to restore agent history, sessionId={}", sessionId, e);
        }
        return Optional.empty();
    }
}
