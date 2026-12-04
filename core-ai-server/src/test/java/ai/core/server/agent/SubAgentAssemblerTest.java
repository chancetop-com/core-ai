package ai.core.server.agent;

import ai.core.api.server.session.SessionConfig;
import ai.core.llm.LLMProvider;
import ai.core.llm.LLMProviderConfig;
import ai.core.llm.LLMProviderType;
import ai.core.llm.LLMProviders;
import ai.core.llm.domain.CaptionImageRequest;
import ai.core.llm.domain.CaptionImageResponse;
import ai.core.llm.domain.CompletionRequest;
import ai.core.llm.domain.CompletionResponse;
import ai.core.llm.domain.EmbeddingRequest;
import ai.core.llm.domain.EmbeddingResponse;
import ai.core.llm.domain.RerankingRequest;
import ai.core.llm.domain.RerankingResponse;
import ai.core.llm.streaming.StreamingCallback;
import ai.core.persistence.PersistenceProviders;
import ai.core.server.dataset.DatasetRecordService;
import ai.core.server.dataset.DatasetService;
import ai.core.server.domain.AgentDatasetConfig;
import ai.core.server.domain.AgentDefinition;
import ai.core.server.domain.AgentPublishedConfig;
import ai.core.server.domain.AgentStatus;
import ai.core.server.domain.Dataset;
import ai.core.server.domain.DatasetPermission;
import ai.core.server.domain.DatasetType;
import ai.core.server.domain.DefinitionType;
import ai.core.server.domain.ToolRef;
import ai.core.server.gateway.GatewayRoutingEngine;
import ai.core.server.gateway.GatewayTrafficPlane;
import ai.core.server.settings.SystemSettingsService;
import ai.core.server.skill.SkillToolAssembler;
import ai.core.server.systemprompt.SystemPromptService;
import ai.core.server.tool.ToolRegistryService;
import ai.core.tool.ToolCall;
import ai.core.tool.registry.ToolRegistryFactory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * @author Xander
 */
class SubAgentAssemblerTest {
    private SubAgentAssembler assembler;
    private SystemSettingsService systemSettingsService;

    @BeforeEach
    void setUp() {
        assembler = new SubAgentAssembler();
        var providers = new LLMProviders();
        providers.addProvider(LLMProviderType.LITELLM, new StubLLMProvider());
        providers.setDefaultProvider(LLMProviderType.LITELLM);
        assembler.llmProviders = providers;
        assembler.persistenceProviders = new PersistenceProviders();
        systemSettingsService = mock(SystemSettingsService.class);
        assembler.systemSettingsService = systemSettingsService;
        assembler.gatewayRoutingEngine = mock(GatewayRoutingEngine.class);
        assembler.skillToolAssembler = mock(SkillToolAssembler.class);
        assembler.datasetService = mock(DatasetService.class);
        assembler.datasetRecordService = mock(DatasetRecordService.class);
    }

    @Test
    void blankModelFallsBackToSystemSettingsModel() {
        when(systemSettingsService.configuredLlmModel()).thenReturn("deepseek-flash");
        when(assembler.gatewayRoutingEngine.defaultChatModelId(GatewayTrafficPlane.AGENT)).thenReturn("deepseek-v4-flash");
        var config = new SessionConfig();
        config.model = "";

        var agent = assembler.buildAgent(buildConfig(config));

        assertEquals("deepseek-flash", agent.getModel());
    }

    @Test
    void blankModelFallsBackToGatewayDefaultWhenSystemSettingsUnset() {
        when(assembler.gatewayRoutingEngine.defaultChatModelId(GatewayTrafficPlane.AGENT)).thenReturn("deepseek-v4-flash");
        var config = new SessionConfig();
        config.model = "   ";

        var agent = assembler.buildAgent(buildConfig(config));

        assertEquals("deepseek-v4-flash", agent.getModel());
    }

    @Test
    void blankModelFallsBackToLegacyConfigWhenGatewayHasNoDefault() {
        when(assembler.gatewayRoutingEngine.defaultChatModelId(GatewayTrafficPlane.AGENT)).thenReturn(null);
        when(systemSettingsService.llmModel()).thenReturn("deepseek/deepseek-v4-flash");
        var config = new SessionConfig();
        config.model = "   ";

        var agent = assembler.buildAgent(buildConfig(config));

        assertEquals("deepseek/deepseek-v4-flash", agent.getModel());
    }

    @Test
    void explicitModelStillWins() {
        when(systemSettingsService.configuredLlmModel()).thenReturn("deepseek-flash");
        var config = new SessionConfig();
        config.model = "deepseek-v4-flash";

        var agent = assembler.buildAgent(buildConfig(config));

        assertEquals("deepseek-v4-flash", agent.getModel());
    }

    @Test
    void nullConfigAlsoResolvesDefaultModel() {
        when(systemSettingsService.configuredLlmModel()).thenReturn("deepseek-flash");

        var agent = assembler.buildAgent(buildConfig(null));

        assertEquals("deepseek-flash", agent.getModel());
    }

    @Test
    void pinnedModelWithoutMultiModalModelFallsBackToSystemSetting() {
        when(systemSettingsService.captionImageModel()).thenReturn("azure/responses/gpt-5-mini");
        var config = new SessionConfig();
        config.model = "deepseek/deepseek-v4-flash";

        var agent = assembler.buildAgent(buildConfig(config));

        assertEquals("azure/responses/gpt-5-mini", agent.getMultiModalModel());
    }

    @Test
    void explicitMultiModalModelWins() {
        when(systemSettingsService.captionImageModel()).thenReturn("system-mm-model");
        var config = new SessionConfig();
        config.model = "deepseek/deepseek-v4-flash";
        config.multiModalModel = "explicit-mm-model";

        var agent = assembler.buildAgent(buildConfig(config));

        assertEquals("explicit-mm-model", agent.getMultiModalModel());
    }

    @Test
    void preferCaptionPathForcesCaptionRouting() {
        when(systemSettingsService.captionImageModel()).thenReturn("system-mm-model");
        var config = new SessionConfig();
        config.model = "azure/gpt-5-mini";
        config.preferCaptionPath = Boolean.TRUE;

        var agent = assembler.buildAgent(buildConfig(config));

        org.junit.jupiter.api.Assertions.assertFalse(agent.getExecutionContext().isVisionNative());
    }

    @Test
    void nullConfigFallsBackToSystemSetting() {
        when(systemSettingsService.captionImageModel()).thenReturn("system-mm-model");

        var agent = assembler.buildAgent(buildConfig(null));

        assertEquals("system-mm-model", agent.getMultiModalModel());
    }

    @Test
    void runtimeAssemblerRejectsDraftAgentDependency() {
        var store = mock(AgentDefinitionStore.class);
        var draft = definition("draft-sub", DefinitionType.AGENT, AgentStatus.DRAFT);
        when(store.get(draft.id)).thenReturn(Optional.of(draft));
        assembler.agentDefinitionStore = store;
        assembler.toolRegistryService = mock(ToolRegistryService.class);

        var tools = assembler.assemble(List.of(draft.id), "run-1", "caller-1");

        assertTrue(tools.isEmpty());
        verifyNoInteractions(assembler.toolRegistryService);
    }

    @Test
    void assemblyDefersSubAgentToolResolution() {
        var definition = definition("devops-sub", DefinitionType.AGENT, AgentStatus.PUBLISHED);
        definition.name = "devops-sub";
        definition.description = "devops helper";
        definition.publishedConfig = new AgentPublishedConfig();
        definition.publishedConfig.tools = List.of(ToolRef.fromLegacyToolId("builtin-all"));
        var store = mock(AgentDefinitionStore.class);
        when(store.get(definition.id)).thenReturn(Optional.of(definition));
        assembler.agentDefinitionStore = store;
        var registryService = mock(ToolRegistryService.class);
        assembler.toolRegistryService = registryService;

        var tools = assembler.assemble(List.of(definition.id), "run-1", "caller-1");

        assertEquals(1, tools.size());
        assertEquals("devops-sub", tools.getFirst().getName());
        assertNull(tools.getFirst().getSubAgent());
        verifyNoInteractions(registryService);
    }

    @Test
    void runtimeAssemblerRejectsPublishedLlmCallInSubAgentSlot() {
        var store = mock(AgentDefinitionStore.class);
        var llm = definition("llm-sub", DefinitionType.LLM_CALL, AgentStatus.PUBLISHED);
        llm.publishedConfig = new AgentPublishedConfig();
        when(store.get(llm.id)).thenReturn(Optional.of(llm));
        assembler.agentDefinitionStore = store;
        assembler.toolRegistryService = mock(ToolRegistryService.class);

        var tools = assembler.assemble(List.of(llm.id), "run-1", "caller-1");

        assertTrue(tools.isEmpty());
        verifyNoInteractions(assembler.toolRegistryService);
    }

    @Test
    void subAgentToolResolutionReceivesAuthenticatedCaller() {
        var definition = definition("published-sub", DefinitionType.AGENT, AgentStatus.PUBLISHED);
        definition.publishedConfig = new AgentPublishedConfig();
        definition.publishedConfig.tools = List.of(ToolRef.fromLegacyToolId("llm-call:target"));
        var expected = ToolRegistryFactory.createEmpty();
        var registryService = mock(ToolRegistryService.class);
        when(registryService.resolveToToolRegistry(
            definition.publishedConfig.tools, "run-1", "caller-1")).thenReturn(expected);
        assembler.toolRegistryService = registryService;

        var actual = assembler.resolveToolsToRegistry(definition, "run-1", "caller-1");

        assertSame(expected, actual);
        verify(registryService).resolveToToolRegistry(
            definition.publishedConfig.tools, "run-1", "caller-1");
    }

    @Test
    void topLevelDraftAgentWithoutToolsResolvesAnEmptyRegistry() {
        var definition = definition("draft-top-level", DefinitionType.AGENT, AgentStatus.DRAFT);
        definition.publishedConfig = new AgentPublishedConfig();
        assembler.toolRegistryService = mock(ToolRegistryService.class);

        var actual = assembler.resolveTopLevelToolsToRegistry(definition, "session-1", "owner-1");

        assertNotNull(actual);
        verifyNoInteractions(assembler.toolRegistryService);
    }

    @Test
    void topLevelDraftAgentResolvesConfiguredToolsWithoutSubAgentEligibilityCheck() {
        var definition = definition("draft-top-level", DefinitionType.AGENT, AgentStatus.DRAFT);
        definition.publishedConfig = new AgentPublishedConfig();
        definition.publishedConfig.tools = List.of(ToolRef.fromLegacyToolId("builtin-service"));
        var expected = ToolRegistryFactory.createEmpty();
        var registryService = mock(ToolRegistryService.class);
        when(registryService.resolveToToolRegistryForChatSession(
            definition.publishedConfig.tools, "session-1", "owner-1")).thenReturn(expected);
        assembler.toolRegistryService = registryService;

        var actual = assembler.resolveTopLevelToolsToRegistry(definition, "session-1", "owner-1");

        assertSame(expected, actual);
    }

    @Test
    @SuppressWarnings("unchecked")
    void subAgentWiresDatasetToolsInstructionsAndVars() {
        var definition = definition("dataset-sub", DefinitionType.AGENT, AgentStatus.PUBLISHED);
        var published = new AgentPublishedConfig();
        published.systemPrompt = "You are the dataset manager agent.";
        var datasetConfig = new AgentDatasetConfig();
        datasetConfig.datasetId = "dataset-1";
        datasetConfig.permission = DatasetPermission.FULL;
        published.datasetConfig = List.of(datasetConfig);
        definition.publishedConfig = published;

        var dataset = new Dataset();
        dataset.id = "dataset-1";
        dataset.name = "meta_ai_data";
        dataset.description = "Meta ads workspace data";
        dataset.type = DatasetType.GENERAL;
        when(assembler.datasetService.get("dataset-1")).thenReturn(dataset);

        var registry = ToolRegistryFactory.createEmpty();
        var registryService = mock(ToolRegistryService.class);
        when(registryService.resolveToToolRegistry(any(), eq("session-1"), eq("caller-1"))).thenReturn(registry);
        assembler.toolRegistryService = registryService;

        var agent = assembler.buildSubAgent(definition, "session-1", "caller-1");

        var toolNames = agent.getExecutionContext().getToolRegistry().getToolCalls().stream()
                .map(ToolCall::getName)
                .toList();
        assertTrue(toolNames.contains("query_dataset_records"));
        assertTrue(toolNames.contains("insert_dataset_record"));
        assertTrue(toolNames.contains("update_dataset_record"));
        assertTrue(toolNames.contains("delete_dataset_record"));
        assertTrue(agent.getSystemPrompt().contains("## Dataset Management"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void subAgentWithoutDatasetConfigStaysUnchanged() {
        var definition = definition("plain-sub", DefinitionType.AGENT, AgentStatus.PUBLISHED);
        definition.publishedConfig = new AgentPublishedConfig();

        var registry = ToolRegistryFactory.createEmpty();
        var registryService = mock(ToolRegistryService.class);
        when(registryService.resolveToToolRegistry(any(), eq("session-1"), eq("caller-1"))).thenReturn(registry);
        assembler.toolRegistryService = registryService;

        var agent = assembler.buildSubAgent(definition, "session-1", "caller-1");

        assertTrue(agent.getExecutionContext().getToolRegistry().getToolCalls().isEmpty());
        verifyNoInteractions(assembler.datasetService);
    }

    @Test
    void toSessionConfigFallsBackToInlinePromptWhenPublishedSystemPromptIdIsBlank() {
        assembler.systemPromptService = mock(SystemPromptService.class);
        var definition = definition("blank-prompt-agent", DefinitionType.AGENT, AgentStatus.PUBLISHED);
        definition.publishedConfig = new AgentPublishedConfig();
        definition.publishedConfig.systemPromptId = "";
        definition.publishedConfig.systemPrompt = "You are a helpful image generator.";

        var config = assembler.toSessionConfig(definition);

        assertEquals("You are a helpful image generator.", config.systemPrompt);
        verifyNoInteractions(assembler.systemPromptService);
    }

    @Test
    void toSessionConfigFallsBackToInlinePromptWhenEditableSystemPromptIdIsWhitespace() {
        assembler.systemPromptService = mock(SystemPromptService.class);
        var definition = definition("whitespace-prompt-agent", DefinitionType.AGENT, AgentStatus.DRAFT);
        definition.systemPromptId = "   ";
        definition.systemPrompt = "Inline draft prompt.";

        var config = assembler.toSessionConfig(definition);

        assertEquals("Inline draft prompt.", config.systemPrompt);
        verifyNoInteractions(assembler.systemPromptService);
    }

    @Test
    void toSessionConfigResolvesManagedPromptWhenSystemPromptIdIsNonBlank() {
        assembler.systemPromptService = mock(SystemPromptService.class);
        when(assembler.systemPromptService.resolveContent("prompt-1")).thenReturn("Managed prompt content.");
        var definition = definition("managed-prompt-agent", DefinitionType.AGENT, AgentStatus.PUBLISHED);
        definition.publishedConfig = new AgentPublishedConfig();
        definition.publishedConfig.systemPromptId = "prompt-1";
        definition.publishedConfig.systemPrompt = "Stale inline prompt.";

        var config = assembler.toSessionConfig(definition);

        assertEquals("Managed prompt content.", config.systemPrompt);
        verify(assembler.systemPromptService).resolveContent("prompt-1");
    }

    private AgentDefinition definition(String id, DefinitionType type, AgentStatus status) {
        var definition = new AgentDefinition();
        definition.id = id;
        definition.type = type;
        definition.status = status;
        return definition;
    }

    private SubAgentAssembler.BuildAgentConfig buildConfig(SessionConfig config) {
        return new SubAgentAssembler.BuildAgentConfig(config, ToolRegistryFactory.createEmpty(), null,
                "test-agent", null, null, null, null, null);
    }

    static class StubLLMProvider extends LLMProvider {
        StubLLMProvider() {
            super(new LLMProviderConfig("stub-model", 0.7, null));
        }

        @Override
        protected CompletionResponse doCompletion(CompletionRequest request) {
            throw new UnsupportedOperationException("not used in tests");
        }

        @Override
        protected CompletionResponse doCompletionStream(CompletionRequest request, StreamingCallback callback) {
            throw new UnsupportedOperationException("not used in tests");
        }

        @Override
        public EmbeddingResponse embeddings(EmbeddingRequest request) {
            throw new UnsupportedOperationException("not used in tests");
        }

        @Override
        public RerankingResponse rerankings(RerankingRequest request) {
            throw new UnsupportedOperationException("not used in tests");
        }

        @Override
        public CaptionImageResponse captionImage(CaptionImageRequest request) {
            throw new UnsupportedOperationException("not used in tests");
        }

        @Override
        public int maxTokens() {
            return 4096;
        }

        @Override
        public String name() {
            return "stub-llm";
        }
    }
}
