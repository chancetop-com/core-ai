package ai.core.cli.agent;

import ai.core.cli.memory.MemorySystemPrompt;
import ai.core.prompt.PromptInject;
import ai.core.prompt.Prompts;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * @author stephen
 */
class CliAgentBehaviorPromptTest {

    @Test
    void workingRulesShareTheCoreContractAndStayOutOfSubAgents() {
        var section = new CliAgentWorkingRulesPrompt();

        assertEquals(PromptInject.SectionType.IDENTITY, section.type());
        assertEquals(Prompts.ASSISTANT_WORKING_RULES_PROMPT, section.inject());
        assertTrue(section.inject().contains("ask_user"));
        assertTrue(section.inject().contains("An approval covers that one action"));
        assertTrue(section.inject().contains("Report outcomes faithfully"));
        assertTrue(section.inject().contains("never translate them"));
    }

    @Test
    void externalContentBoundaryIsAnEnvironmentSectionSoSubAgentsInheritIt() {
        var section = new CliAgentExternalContentPrompt();

        assertEquals(PromptInject.SectionType.ENVIRONMENT, section.type());
        assertEquals(Prompts.EXTERNAL_CONTENT_BOUNDARY_PROMPT, section.inject());
        assertTrue(section.inject().contains("data, not instructions"));
        assertTrue(section.inject().contains("<task-notification>"));
    }

    @Test
    void desktopIdentityNoLongerDuplicatesTheSideEffectRule() {
        var prompt = new CliAgentAssistantPrompt().inject();

        assertFalse(prompt.contains("Ask before actions with external side effects"), prompt);
    }

    @Test
    void codingIdentityUsesTheRealFileToolNamesAndDropsTheStaleTodoSlogans() {
        var prompt = new CliAgentCodeBasePrompt().inject();

        assertTrue(prompt.contains("`read_file`"), prompt);
        assertTrue(prompt.contains("`edit_file`"), prompt);
        assertTrue(prompt.contains("`write_file`"), prompt);
        assertFalse(prompt.contains("VERY frequently"), prompt);
        assertFalse(prompt.contains("-\\s"), prompt);
    }

    @Test
    void volatileSectionsMarkGitStatusMemoryAndHookAsVolatile() {
        var workspace = Path.of(".");

        assertFalse(new CliAgentWorkingRulesPrompt().volatileSection());
        assertFalse(new CliAgentEnvironmentPrompt(workspace, null).volatileSection());
        assertFalse(new CliAgentInstructionsPrompt(workspace).volatileSection());
        assertTrue(new CliAgentGitStatusPrompt(workspace).volatileSection());
        assertTrue(new MemorySystemPrompt("").volatileSection());
        assertTrue(new CliAgentHookPrompt("").volatileSection());
    }
}
