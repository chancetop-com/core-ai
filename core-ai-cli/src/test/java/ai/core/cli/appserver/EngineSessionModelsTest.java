package ai.core.cli.appserver;

import ai.core.agent.Agent;
import ai.core.cli.config.LlmProviderProfile;
import ai.core.cli.config.LlmProviderStore;
import ai.core.llm.LLMProviderConfig;
import ai.core.llm.LLMProviderType;
import ai.core.llm.LLMProviders;
import ai.core.llm.providers.LiteLLMProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * @author stephen
 */
class EngineSessionModelsTest {
    @TempDir
    Path tempDir;

    private LLMProviders providersWithLitellm() {
        var providers = new LLMProviders();
        providers.addProvider(LLMProviderType.LITELLM,
                new LiteLLMProvider(new LLMProviderConfig("server-model", 0.7d, null), "http://localhost:4000", "k"));
        return providers;
    }

    private LiteLLMProvider provider(String model, String baseUrl) {
        return new LiteLLMProvider(new LLMProviderConfig(model, 0.7d, null), baseUrl, "sk-fake");
    }

    @Test
    void resolveModelTargetsAllowsPersistedNonLiveSession() {
        var targets = EngineSessionRegistry.resolveModelTargets("s1", Map.of(), "s1"::equals);
        assertTrue(targets.isEmpty());
    }

    @Test
    void resolveModelTargetsRejectsUnknownSession() {
        var error = assertThrows(RpcException.class,
                () -> EngineSessionRegistry.resolveModelTargets("missing-session", Map.of(), ignored -> false));
        assertEquals("SESSION_NOT_FOUND", error.data().path("code").asText());
    }

    @Test
    void resolveModelTargetsHandlesGlobalScopeWhenNoLiveSessions() {
        var targets = EngineSessionRegistry.resolveModelTargets(null, Map.of(), ignored -> false);
        assertTrue(targets.isEmpty());
    }

    @Test
    void applyModelPersistsForEvictedPersistedSession() {
        var models = new EngineSessionModels(providersWithLitellm(), tempDir);
        var applied = models.applyModel(List.of(), "gpt-5", LLMProviderType.LITELLM, "s1");

        assertEquals(List.of("s1"), applied);
        var stored = models.stored("s1");
        assertEquals("gpt-5", stored.model);
        assertEquals("litellm", stored.provider);
        assertEquals("server", stored.connectionId);

        var reloaded = new SessionModelStore(tempDir).model("s1").orElseThrow();
        assertEquals("gpt-5", reloaded.model);
        assertEquals("litellm", reloaded.provider);
        assertEquals("server", reloaded.connectionId);
    }

    @Test
    void applyModelRejectsUnconfiguredProviderBeforePersisting() {
        var models = new EngineSessionModels(providersWithLitellm(), tempDir);
        var error = assertThrows(RpcException.class,
                () -> models.applyModel(List.of(), "gpt-5", LLMProviderType.OPENAI, "s1"));

        assertEquals("MODEL_UNAVAILABLE", error.data().path("code").asText());
        assertNull(models.stored("s1"));
    }

    @Test
    void applyStoredResolvesExactAliasLitellmAndFallsBackOnDeletedConnection() throws Exception {
        var store = LlmProviderStore.load(tempDir.resolve("llm-providers.json"), tempDir.resolve("agent.properties"));
        var minimax = LlmProviderProfile.preset("minimax");
        minimax.models = List.of("MiniMax-M4");
        minimax.defaultModel = "MiniMax-M4";
        minimax.legacyAliases = List.of("deepseek");
        store.saveProfile(minimax);

        var serverProvider = provider("claude-sonnet-4", "https://uat.example.com/v1");
        var minimaxProvider = provider("MiniMax-M4", "https://api.minimax.cn/v1");
        var providers = new LLMProviders();
        providers.addProvider("server", LLMProviderType.LITELLM, serverProvider);
        providers.addProvider("minimax", null, minimaxProvider);
        providers.setDefaultProviderId("server");

        Files.writeString(tempDir.resolve("models.json"), """
                {
                  "s-deleted": {"connectionId": "removed-conn", "provider": "removed-conn", "model": "Old-Model"},
                  "s-alias": {"provider": "deepseek", "model": "MiniMax-M4"},
                  "s-litellm": {"provider": "litellm", "model": "claude-sonnet-4"}
                }
                """);

        var models = new EngineSessionModels(providers, store, tempDir);

        var deletedAgent = Agent.builder().llmProvider(serverProvider).model("claude-sonnet-4").build();
        models.applyStored("s-deleted", deletedAgent);
        assertSame(serverProvider, deletedAgent.getLLMProvider());
        assertEquals("claude-sonnet-4", deletedAgent.getModel());

        var aliasAgent = Agent.builder().llmProvider(serverProvider).model("claude-sonnet-4").build();
        models.applyStored("s-alias", aliasAgent);
        assertSame(minimaxProvider, aliasAgent.getLLMProvider());
        assertEquals("MiniMax-M4", aliasAgent.getModel());

        var litellmAgent = Agent.builder().llmProvider(minimaxProvider).model("MiniMax-M4").build();
        models.applyStored("s-litellm", litellmAgent);
        assertSame(serverProvider, litellmAgent.getLLMProvider());
        assertEquals("claude-sonnet-4", litellmAgent.getModel());

        // Exact connectionId match beats alias when a real "deepseek" profile is later added
        var realDeepSeek = provider("deepseek-chat", "https://api.deepseek.com/v1");
        providers.addProvider("deepseek", LLMProviderType.DEEPSEEK, realDeepSeek);
        var exactWins = models.resolveStoredConnection(models.stored("s-alias"));
        assertEquals("deepseek", exactWins.connectionId());
        assertSame(realDeepSeek, exactWins.provider());
    }
}
