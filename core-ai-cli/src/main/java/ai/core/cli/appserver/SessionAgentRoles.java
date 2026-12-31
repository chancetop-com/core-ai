package ai.core.cli.appserver;

import ai.core.agent.profile.AgentProfile;
import ai.core.agent.profile.AgentProfileKind;
import ai.core.cli.agent.CliAgent;

/**
 * Resolves top-level session roles. Only session-kind profiles from the built-in roles and the
 * user-global agent directory are valid; a role without tools is rejected so a session never
 * silently falls back to the full tool set or to an empty one.
 *
 * @author stephen
 */
final class SessionAgentRoles {
    static AgentProfile resolve(String name) {
        var profile = CliAgent.sessionAgentProfiles().get(name).orElse(null);
        if (profile == null || profile.kind() != AgentProfileKind.SESSION) {
            throw RpcException.business("AGENT_PROFILE_NOT_FOUND", "session agent not found: " + name, "agent", name);
        }
        var tools = profile.effectiveTools();
        if (tools == null || tools.isEmpty()) {
            throw RpcException.business("AGENT_PROFILE_NO_TOOLS", "session agent has no tools: " + name, "agent", name);
        }
        return profile;
    }

    private SessionAgentRoles() {
    }
}
