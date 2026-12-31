package ai.core.agent.profile;

import ai.core.defaultagents.DefaultDispatcherAgent;

import java.util.List;

/**
 * Built-in top-level session roles. Priority stays above the user global directory so a user file
 * with the same name overrides the built-in role.
 *
 * @author stephen
 */
public class BuiltinSessionProfileProvider implements AgentProfileProvider {
    private static final List<AgentProfile> PROFILES = List.of(DefaultDispatcherAgent.profile());

    @Override
    public List<AgentProfile> provide() {
        return PROFILES;
    }

    @Override
    public int priority() {
        return 200;
    }
}
