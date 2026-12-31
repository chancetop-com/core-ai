package ai.core.agent;

import ai.core.llm.providers.MockLLMProvider;
import ai.core.prompt.PromptInject;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * @author Xander
 */
class AgentSystemPromptTest {
    private static final String MEMORY = "## Indexed Memory\n- m1 [methods] before submit, grep '{{' to confirm no placeholder is left";

    @Test
    void sectionWithUnclosedMustacheTagIsKeptVerbatim() {
        var agent = builder()
                .systemPrompt("Serve {{shop}}.")
                .systemPromptSection(() -> MEMORY)
                .build();

        assertEquals("Serve Choice.\n\n" + MEMORY, systemText(agent, Map.of("shop", "Choice")));
    }

    @Test
    void sectionsWithoutTemplateAreNotRendered() {
        var agent = builder()
                .systemPromptSection(() -> "use {{name}} literally")
                .systemPromptSection(() -> MEMORY)
                .build();

        assertEquals("", agent.getSystemPrompt());
        assertEquals("use {{name}} literally\n\n" + MEMORY, systemText(agent, Map.of("name", "x")));
    }

    @Test
    void appendixSetAfterBuildIsNotRendered() {
        var agent = builder().systemPrompt("base").build();

        agent.setSystemPromptAppendix(agent.getSystemPromptAppendix() + "\n# Notices\n- \"{{ weekly report\"");

        assertEquals("base\n\n# Notices\n- \"{{ weekly report\"", systemText(agent, Map.of()));
    }

    @Test
    void emptyPromptFallsBackToDefault() {
        var agent = builder().build();

        assertEquals("you are a helpful assistant", systemText(agent, Map.of()));
    }

    @Test
    void promptInjectVolatileDefaultMatchesSectionType() {
        assertFalse(typedSection(PromptInject.SectionType.IDENTITY, "id").volatileSection());
        assertFalse(typedSection(PromptInject.SectionType.ENVIRONMENT, "env").volatileSection());
        assertFalse(typedSection(PromptInject.SectionType.INSTRUCTIONS, "inst").volatileSection());
        assertFalse(typedSection(PromptInject.SectionType.CUSTOM, "custom").volatileSection());
        assertTrue(typedSection(PromptInject.SectionType.MEMORY, "mem").volatileSection());
        assertTrue(typedSection(PromptInject.SectionType.HOOK, "hook").volatileSection());
    }

    @Test
    void volatileSectionsArePlacedAfterStaticSectionsPreservingRelativeOrder() {
        var agent = builder()
                .systemPromptSections(List.of(
                        typedSection(PromptInject.SectionType.MEMORY, "MEM-1"),
                        typedSection(PromptInject.SectionType.IDENTITY, "ID-1"),
                        typedSection(PromptInject.SectionType.HOOK, "HOOK-1"),
                        typedSection(PromptInject.SectionType.ENVIRONMENT, "ENV-1"),
                        customVolatileSection(PromptInject.SectionType.ENVIRONMENT, "GIT-VOLATILE"),
                        typedSection(PromptInject.SectionType.INSTRUCTIONS, "INST-1"),
                        () -> "CUSTOM-1",
                        typedSection(PromptInject.SectionType.MEMORY, "MEM-2")
                ))
                .build();

        assertEquals(
                "ID-1\n\nENV-1\n\nINST-1\n\nCUSTOM-1\n\nMEM-1\n\nHOOK-1\n\nGIT-VOLATILE\n\nMEM-2",
                systemText(agent, Map.of())
        );
    }

    private PromptInject typedSection(PromptInject.SectionType type, String text) {
        return new FixedSection(type, text, null);
    }

    private PromptInject customVolatileSection(PromptInject.SectionType type, String text) {
        return new FixedSection(type, text, Boolean.TRUE);
    }

    private AgentBuilder builder() {
        return Agent.builder()
                .name("prompt-test")
                .description("test agent")
                .llmProvider(new MockLLMProvider());
    }

    private String systemText(Agent agent, Map<String, Object> variables) {
        return agent.buildSystemMessage(variables).content.getFirst().text;
    }

    private record FixedSection(SectionType type, String text, Boolean volatileOverride) implements PromptInject {
        @Override
        public String inject() {
            return text;
        }

        @Override
        public SectionType type() {
            return type;
        }

        @Override
        public boolean volatileSection() {
            return volatileOverride != null ? volatileOverride : PromptInject.super.volatileSection();
        }
    }
}
