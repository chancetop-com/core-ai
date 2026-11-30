package ai.core.cli.appserver;

import ai.core.llm.LLMProviderConfig;
import ai.core.llm.LLMProviderType;
import ai.core.llm.LLMProviders;
import ai.core.llm.providers.LiteLLMProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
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

        var reloaded = new SessionModelStore(tempDir).model("s1").orElseThrow();
        assertEquals("gpt-5", reloaded.model);
        assertEquals("litellm", reloaded.provider);
    }

    @Test
    void applyModelRejectsUnconfiguredProviderBeforePersisting() {
        var models = new EngineSessionModels(providersWithLitellm(), tempDir);
        var error = assertThrows(RpcException.class,
                () -> models.applyModel(List.of(), "gpt-5", LLMProviderType.OPENAI, "s1"));

        assertEquals("MODEL_UNAVAILABLE", error.data().path("code").asText());
        assertNull(models.stored("s1"));
    }
}
