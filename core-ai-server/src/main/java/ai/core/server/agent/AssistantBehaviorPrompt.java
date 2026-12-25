package ai.core.server.agent;

import ai.core.agent.ExecutionContext;
import ai.core.prompt.PromptInject;
import ai.core.prompt.Prompts;
import ai.core.server.domain.AgentDefinition;

/**
 * Gives the server default assistant (the shared template and every per-user fork) the same working rules and
 * untrusted-content boundary as the CLI and desktop agents. Attached at runtime instead of stored in the agent
 * record because forks freeze the template prompt at fork time and would otherwise keep the old contract.
 *
 * @author stephen
 */
public final class AssistantBehaviorPrompt {

    public static void attach(ExecutionContext context, AgentDefinition definition) {
        if (context == null || !isDefaultAssistant(definition)) return;
        context.getPromptSections().add(new WorkingRules());
        context.getPromptSections().add(new ExternalContentBoundary());
    }

    public static void attach(ExecutionContext context, String agentId, AgentDefinitionStore agentDefinitionStore) {
        if (context == null || agentId == null || agentDefinitionStore == null) return;
        attach(context, agentDefinitionStore.get(agentId).orElse(null));
    }

    static boolean isDefaultAssistant(AgentDefinition definition) {
        return definition != null
            && (PersonalAssistantService.isPersonalAssistant(definition)
            || PersonalAssistantService.isForkableTemplate(definition.id));
    }

    private AssistantBehaviorPrompt() {
    }

    private record WorkingRules() implements PromptInject {
        @Override
        public String inject() {
            return Prompts.ASSISTANT_WORKING_RULES_PROMPT;
        }

        @Override
        public SectionType type() {
            return SectionType.IDENTITY;
        }
    }

    private record ExternalContentBoundary() implements PromptInject {
        @Override
        public String inject() {
            return Prompts.EXTERNAL_CONTENT_BOUNDARY_PROMPT;
        }

        @Override
        public SectionType type() {
            return SectionType.ENVIRONMENT;
        }
    }
}
