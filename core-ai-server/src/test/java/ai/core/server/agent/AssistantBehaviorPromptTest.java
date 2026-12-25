package ai.core.server.agent;

import ai.core.agent.ExecutionContext;
import ai.core.prompt.PromptInject;
import ai.core.prompt.Prompts;
import ai.core.server.domain.AgentDefinition;
import org.junit.jupiter.api.Test;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * @author stephen
 */
class AssistantBehaviorPromptTest {

    private static AgentDefinition template() {
        var definition = new AgentDefinition();
        definition.id = PersonalAssistantService.DEFAULT_ASSISTANT_TEMPLATE_ID;
        return definition;
    }

    @Test
    void attachesSharedRulesToTheDefaultAssistantTemplateAndForks() {
        var context = ExecutionContext.builder().build();

        AssistantBehaviorPrompt.attach(context, template());

        assertEquals(2, context.getPromptSections().size());
        var workingRules = context.getPromptSections().get(0);
        var boundary = context.getPromptSections().get(1);
        assertEquals(PromptInject.SectionType.IDENTITY, workingRules.type());
        assertEquals(Prompts.ASSISTANT_WORKING_RULES_PROMPT, workingRules.inject());
        assertEquals(PromptInject.SectionType.ENVIRONMENT, boundary.type());
        assertEquals(Prompts.EXTERNAL_CONTENT_BOUNDARY_PROMPT, boundary.inject());
    }

    @Test
    void attachesToPersonalAssistantForks() {
        var context = ExecutionContext.builder().build();
        var fork = new AgentDefinition();
        fork.id = "assistant:user-1";
        fork.forkedFrom = PersonalAssistantService.DEFAULT_ASSISTANT_TEMPLATE_ID;

        AssistantBehaviorPrompt.attach(context, fork);

        assertEquals(2, context.getPromptSections().size());
    }

    @Test
    void skipsOtherAgentsAndNullDefinitions() {
        var context = ExecutionContext.builder().build();
        var other = new AgentDefinition();
        other.id = "agent-1";

        AssistantBehaviorPrompt.attach(context, other);
        AssistantBehaviorPrompt.attach(context, (AgentDefinition) null);

        assertTrue(context.getPromptSections().isEmpty());
    }

    @Test
    void rebuildAttachLooksUpTheDefinitionById() {
        var store = mock(AgentDefinitionStore.class);
        when(store.get(PersonalAssistantService.DEFAULT_ASSISTANT_TEMPLATE_ID)).thenReturn(Optional.of(template()));
        var context = ExecutionContext.builder().build();

        AssistantBehaviorPrompt.attach(context, PersonalAssistantService.DEFAULT_ASSISTANT_TEMPLATE_ID, store);

        assertEquals(2, context.getPromptSections().size());
    }

    @Test
    void rebuildAttachSkipsMissingAndUnknownDefinitions() {
        var store = mock(AgentDefinitionStore.class);
        when(store.get("missing-agent")).thenReturn(Optional.empty());
        var context = ExecutionContext.builder().build();

        AssistantBehaviorPrompt.attach(context, "missing-agent", store);
        AssistantBehaviorPrompt.attach(context, (String) null, store);
        AssistantBehaviorPrompt.attach(context, "missing-agent", null);

        assertTrue(context.getPromptSections().isEmpty());
    }
}
