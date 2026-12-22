package ai.core.server.agent;

import ai.core.agent.ExecutionContext;
import ai.core.agent.guard.JsonSchemaCompletionGuard;
import ai.core.agent.guard.RunHarnessState;
import ai.core.llm.LLMProviderType;
import ai.core.llm.LLMProviders;
import ai.core.persistence.PersistenceProviders;
import ai.core.server.domain.AgentBudgetConfig;
import ai.core.server.domain.AgentDefinition;
import ai.core.server.domain.AgentPublishedConfig;
import ai.core.server.domain.AgentStatus;
import ai.core.server.domain.DefinitionType;
import ai.core.server.settings.SystemSettingsService;
import ai.core.server.skill.SkillToolAssembler;
import ai.core.tool.registry.ToolRegistryFactory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * @author Lim Chen
 */
class SubAgentAssemblerHarnessTest {
    private final SubAgentAssembler assembler = new SubAgentAssembler();
    private final AgentDefinition definition = new AgentDefinition();

    @BeforeEach
    void setUp() {
        assembler.llmProviders = new LLMProviders();
        assembler.llmProviders.addProvider(LLMProviderType.LITELLM, new SubAgentAssemblerTest.StubLLMProvider());
        assembler.llmProviders.setDefaultProvider(LLMProviderType.LITELLM);
        assembler.persistenceProviders = new PersistenceProviders();
        assembler.systemSettingsService = mock(SystemSettingsService.class);
        assembler.skillToolAssembler = mock(SkillToolAssembler.class);
        assembler.agentDefinitionStore = mock(AgentDefinitionStore.class);
        definition.id = "agent";
        definition.name = "example";
        definition.type = DefinitionType.AGENT;
        definition.status = AgentStatus.PUBLISHED;
        definition.publishedConfig = new AgentPublishedConfig();
        definition.publishedConfig.model = "main";
        definition.publishedConfig.responseSchema = "{\"type\":\"object\"}";
        definition.publishedConfig.decideFailClosed = Boolean.TRUE;
        definition.publishedConfig.budgetConfig = new AgentBudgetConfig();
        definition.publishedConfig.budgetConfig.maxTokens = 20_000L;
    }

    @Test
    void knownChildDefinitionIsAssembledOnceWithoutAStoreLookupOrContext() {
        var child = assembler.buildSubAgent(definition, "session");
        assertTrue(child.hasStructuredOrOutcomeGuard());
        assertEquals(1, child.getCompletionGuards().stream().filter(JsonSchemaCompletionGuard.class::isInstance).count());
        verifyNoInteractions(assembler.agentDefinitionStore);
    }

    @Test
    void sharedSessionPathReadsOnceAndBindsTheGivenContext() {
        when(assembler.agentDefinitionStore.get("agent")).thenReturn(Optional.of(definition));
        var context = ExecutionContext.empty();
        var input = new SubAgentAssembler.BuildAgentConfig(assembler.toSessionConfig(definition), ToolRegistryFactory.createEmpty(),
            context, "demo", null, "agent", null, null, null);
        var session = assembler.buildAgent(input);
        assertEquals(1, session.getCompletionGuards().stream().filter(JsonSchemaCompletionGuard.class::isInstance).count());
        assertEquals(20_000L, context.getRunBudget().tokens().limitTokens());
        assertTrue(RunHarnessState.isDecideFailClosed(context));
        verify(assembler.agentDefinitionStore).get("agent");
        assembler.agentDefinitionStore = null;
        assertFalse(assembler.buildAgent(input).hasStructuredOrOutcomeGuard());
    }
}
