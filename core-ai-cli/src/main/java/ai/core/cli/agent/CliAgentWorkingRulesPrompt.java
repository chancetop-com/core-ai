package ai.core.cli.agent;

import ai.core.prompt.PromptInject;
import ai.core.prompt.Prompts;

/**
 * The assistant behaviour contract shared with the server default assistant: confirmation of external side
 * effects, when to ask the user instead of guessing, verification and honest reporting, and reply language.
 * Lives in an IDENTITY section because sub agents do not inherit identity and must not be told to ask the user.
 *
 * @author stephen
 */
record CliAgentWorkingRulesPrompt() implements PromptInject {
    @Override
    public String inject() {
        return Prompts.ASSISTANT_WORKING_RULES_PROMPT;
    }

    @Override
    public SectionType type() {
        return SectionType.IDENTITY;
    }
}
