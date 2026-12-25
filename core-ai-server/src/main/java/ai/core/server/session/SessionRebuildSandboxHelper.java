package ai.core.server.session;

import ai.core.agent.ExecutionContext;
import ai.core.sandbox.Sandbox;
import ai.core.sandbox.SandboxConfig;
import ai.core.server.agent.AgentDefinitionStore;
import ai.core.server.agent.AssistantBehaviorPrompt;
import ai.core.server.agent.UserIdentityPrompt;
import ai.core.server.domain.ChatSession;
import ai.core.server.sandbox.SandboxService;
import ai.core.server.tool.CallerContexts;
import ai.core.server.user.UserStore;
import ai.core.session.InProcessAgentSession;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Prepares execution context and sandbox binding during session rebuilds, enforcing detached-no-tools
 * and internal-derived execution constraints.
 *
 * @author xander
 */
final class SessionRebuildSandboxHelper {
    private static final Logger LOGGER = LoggerFactory.getLogger(SessionRebuildSandboxHelper.class);

    private final SessionContextBuilder contextBuilder;
    private final SandboxService sandboxService;
    private final UserStore userStore;
    private final AgentDefinitionStore agentDefinitionStore;

    SessionRebuildSandboxHelper(SessionContextBuilder contextBuilder, SandboxService sandboxService,
                                UserStore userStore, AgentDefinitionStore agentDefinitionStore) {
        this.contextBuilder = contextBuilder;
        this.sandboxService = sandboxService;
        this.userStore = userStore;
        this.agentDefinitionStore = agentDefinitionStore;
    }

    SandboxSetup setup(SessionRebuildManager.RebuildParams params, String agentId) {
        ExecutionContext context = null;
        if (params.userId() != null) {
            context = params.detachedNoTools()
                    ? contextBuilder.buildDetached(params.sessionId(), params.userId())
                    : contextBuilder.build(params.sessionId(), params.userId(),
                    SandboxSubagentOutputSinkFactory.of(sandboxService, params.sessionId()));
            var user = userStore.get(params.userId()).orElse(null);
            context.setCaller(CallerContexts.fromUser(user));
            if (!params.detachedNoTools()) UserIdentityPrompt.attach(context, agentId, agentDefinitionStore, user);
            if (!params.detachedNoTools()) AssistantBehaviorPrompt.attach(context, agentId, agentDefinitionStore);
            if (params.state() != null && ChatSession.SCOPE_INTERNAL_DERIVED.equals(params.state().internalAccessScope)) {
                context.getCustomVariables().put(ChatSession.CTX_INTERNAL_DERIVED, Boolean.TRUE);
            }
        }
        var sessionRef = new InProcessAgentSession[1];
        if (params.detachedNoTools() || context == null) {
            return new SandboxSetup(context, sessionRef, false);
        }
        var sandboxOn = sandboxService.isSandboxEnabled(params.sandboxConfig());
        var sandbox = createOrReattachSandbox(params.sessionId(), params.userId(), params.sandboxConfig(),
                params.agentName(), sessionRef, params.allowSandboxReattach());
        if (sandbox != null) context.sandbox(sandbox);
        return new SandboxSetup(context, sessionRef, sandboxOn);
    }

    private Sandbox createOrReattachSandbox(String sessionId, String userId, SandboxConfig sandboxConfig, String agentName,
                                            InProcessAgentSession[] sessionRef, boolean allowSandboxReattach) {
        var sandbox = allowSandboxReattach
                ? reattachExistingSandbox(sessionId, userId, sandboxConfig, agentName, sessionRef) : null;
        if (sandbox == null) {
            sandbox = sandboxService.createSessionSandbox(sandboxConfig, sessionId, userId, agentName, event -> {
                if (sessionRef[0] != null) sessionRef[0].dispatchEvent(event);
            });
        }
        return sandbox;
    }

    private Sandbox reattachExistingSandbox(String sessionId, String userId, SandboxConfig sandboxConfig, String agentName,
                                            InProcessAgentSession[] sessionRef) {
        var existingSandboxId = sandboxService.getSandboxId(sessionId);
        if (existingSandboxId == null) return null;
        var sandbox = sandboxService.reattachOrCreateSandbox(existingSandboxId, sandboxConfig, sessionId, userId, agentName,
                event -> {
                    if (sessionRef[0] != null) sessionRef[0].dispatchEvent(event);
                });
        if (sandbox != null) {
            LOGGER.info("reattached to existing sandbox during rebuild, sessionId={}, sandboxId={}", sessionId, existingSandboxId);
        }
        return sandbox;
    }

    record SandboxSetup(ExecutionContext context, InProcessAgentSession[] sessionRef, boolean sandboxOn) { }
}
