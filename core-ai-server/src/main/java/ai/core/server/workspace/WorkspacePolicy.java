package ai.core.server.workspace;

import ai.core.server.domain.AgentSandboxConfig;
import ai.core.server.sandbox.SandboxService;

/**
 * How a new session should treat persistent workspaces. {@code enabled == null} follows the
 * deployment switch; {@code false} explicitly opts out (agent config decides), and {@code true}
 * requires a workspace. Size/profile/image/scripts/idle sleep are creation parameters of the
 * default workspace only.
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
    public static WorkspacePolicy inherit() {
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
        if (agentConfig == null) return inherit();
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
