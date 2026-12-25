package ai.core.cli.agent;

import ai.core.prompt.PromptInject;
import ai.core.prompt.Prompts;

/**
 * Marks external content (tool output, web pages, MCP responses, other agents' messages) as data rather than
 * instructions. Lives in an ENVIRONMENT section so sub agents, which inherit environment, instructions and
 * memory sections, receive the same boundary.
 *
 * @author stephen
 */
record CliAgentExternalContentPrompt() implements PromptInject {
    @Override
    public String inject() {
        return Prompts.EXTERNAL_CONTENT_BOUNDARY_PROMPT;
    }

    @Override
    public SectionType type() {
        return SectionType.ENVIRONMENT;
    }
}
