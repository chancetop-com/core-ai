package ai.core.cli.agent;

import ai.core.prompt.PromptInject;

/**
 * The role prompt of a session agent profile, appended after the identity section. Kept verbatim
 * (not rendered as a Mustache template) so profile text may hold any characters.
 *
 * @author stephen
 */
record CliAgentRolePrompt(String rolePrompt) implements PromptInject {
    @Override
    public String inject() {
        return rolePrompt == null ? "" : rolePrompt;
    }

    @Override
    public SectionType type() {
        return SectionType.CUSTOM;
    }
}
