package ai.core.server.workspace;

import ai.core.server.domain.AgentSandboxConfig;
import ai.core.server.sandbox.SandboxService;

/**
 * How a new session should treat persistent workspaces. Only an explicit {@code true} binds a
 * workspace; {@code null} means the agent never opted in and {@code false} records a deliberate
 * opt-out. The deployment switch ({@code sys.workspace.enabled}) and this opt-in are independent:
 * the switch makes the feature available, the agent flag decides whether it is used.
 * Size/profile/image/scripts/idle sleep are creation parameters of the default workspace only.
 *
 * @author stephen
 */
public record WorkspacePolicy(
        Boolean enabled,
        Integer sizeGb,
        String profile,
        String image,
        String bootstrapScript,
        String startScript,
        Integer idleSleepMinutes) {
    /**
     * The caller has no agent-level workspace setting: no workspace is bound.
     */
    public static WorkspacePolicy unset() {
        return new WorkspacePolicy(null, null, null, null, null, null, null);
    }

    public static WorkspacePolicy disabled() {
        return new WorkspacePolicy(Boolean.FALSE, null, null, null, null, null, null);
    }

    /**
     * Workspace opt-in lives in the agent sandbox config. A disabled sandbox and an agent without
     * sandbox config both land here: the sandbox must be able to run before a workspace can be bound.
     */
    public static WorkspacePolicy of(AgentSandboxConfig agentConfig, SandboxService sandboxService) {
        if (!sandboxService.isSandboxEnabled(sandboxService.getEffectiveConfig(agentConfig))) return disabled();
        if (agentConfig == null) return unset();
        return new WorkspacePolicy(agentConfig.workspaceEnabled, agentConfig.workspaceSizeGb,
                agentConfig.workspaceProfile, agentConfig.image,
                agentConfig.workspaceBootstrapScript, agentConfig.workspaceStartScript,
                agentConfig.workspaceIdleSleepMinutes);
    }

    public WorkspacePolicy(Boolean enabled, Integer sizeGb, String profile) {
        this(enabled, sizeGb, profile, null, null, null, null);
    }

    public WorkspacePolicy(Boolean enabled, Integer sizeGb, String profile, String image) {
        this(enabled, sizeGb, profile, image, null, null, null);
    }
}
