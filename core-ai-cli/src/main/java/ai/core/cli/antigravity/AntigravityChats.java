package ai.core.cli.antigravity;

import ai.core.agent.Agent;
import ai.core.agent.ExecutionContext;
import ai.core.api.server.session.AgentEventListener;
import ai.core.api.server.session.SessionStatus;
import ai.core.api.server.session.StatusChangeEvent;
import ai.core.cli.config.LlmProviderStore;
import ai.core.llm.LLMProvider;
import ai.core.llm.LLMProviders;
import ai.core.persistence.PersistenceProvider;
import ai.core.session.InProcessAgentSession;

import java.nio.file.Path;
import java.util.Map;

/**
 * The chats of an engine that run in Antigravity instead of core-ai's own agent.
 *
 * @author xander
 */
public final class AntigravityChats {
    /** Only the engine offers the connection; a terminal can run {@code agy} itself. */
    public static void register(LlmProviderStore store, LLMProviders providers) {
        for (var profile : store.profiles()) {
            if (profile == null || !profile.runsOwnAgent() || !profile.hasEndpoint()) continue;
            providers.addProvider(profile.id, null, new AntigravityConnection(profile.effectiveDefaultModel()));
        }
    }

    public static boolean isAntigravity(LLMProvider provider) {
        return provider instanceof AntigravityConnection;
    }

    private final Path workspace;
    private final PersistenceProvider persistence;
    private final AntigravitySessions sessions;

    public AntigravityChats(Path workspace, Path sessionsDir, PersistenceProvider persistence) {
        this.workspace = workspace;
        this.persistence = persistence;
        this.sessions = new AntigravitySessions(sessionsDir);
    }

    public AntigravitySessions sessions() {
        return sessions;
    }

    public AntigravityAgent open(String sessionId) {
        return new AntigravityAgent(sessionId, workspace, sessions);
    }

    /** @param runner null for a chat that runs on another model */
    public void attach(String sessionId, InProcessAgentSession session, AntigravityAgent runner) {
        if (runner == null) session.onEvent(otherModel(sessionId));
        else runner.bind(session.permissions());
    }

    /** As soon as a turn begins on another model, agy no longer knows the whole chat. */
    AgentEventListener otherModel(String sessionId) {
        return new AgentEventListener() {
            @Override
            public void onStatusChange(StatusChangeEvent event) {
                if (event.status == SessionStatus.RUNNING) sessions.remove(sessionId);
            }
        };
    }

    /** Holds the conversation and reports its usage. It gets none of core-ai's prompts, tools or memory: agy has its own. */
    public Agent agent(String sessionId, AntigravityAgent runner, LLMProvider connection) {
        var agent = Agent.builder()
                .name("antigravity")
                .llmProvider(connection)
                .persistenceProvider(persistence)
                .compression(false)
                .toolCallPruning(false)
                .doomLoopDetection(false)
                .todoCompletionGuard(false)
                .build();
        agent.setExecutionContext(ExecutionContext.builder()
                .sessionId(sessionId)
                .customVariables(Map.of("workspace", workspace.toString()))
                .persistenceProvider(persistence)
                .build());
        agent.setTurnRunner(runner);
        return agent;
    }
}
