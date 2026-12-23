package ai.core.api.server.skill;

import core.framework.api.json.Property;

import java.util.List;

/**
 * One runtime tool a skill's scripts need the model to be able to call; the agent must bind one of
 * {@code satisfied_by} for the tool to work.
 *
 * @author core-ai
 */
public class SkillRuntimeRequirementView {
    @Property(name = "tool")
    public String tool;

    @Property(name = "satisfied_by")
    public List<String> satisfiedBy;
}
