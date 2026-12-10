package ai.core.cli.appserver;

import ai.core.api.server.gateway.GatewayAvailableModelView;
import ai.core.cli.auth.AuthConfig;
import ai.core.cli.config.LlmProviderStore;
import ai.core.llm.LLMProviders;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * @author stephen
 */
class ModelListBuilderTest {
    private static AuthConfig signedInAuth() {
        return new AuthConfig("https://dev.example.com", "test-key", "u1", "Stephen", "user",
                "2026-12-10T00:00:00Z", true, false);
    }

    private static GatewayAvailableModelView serverModel(String id) {
        var view = new GatewayAvailableModelView();
        view.modelId = id;
        return view;
    }

    private static String serverDefaultModel(ModelListBuilder builder) {
        var result = builder.build(signedInAuth(), true, LLMProviders.SERVER_CONNECTION_ID);
        return result.path("connections").get(0).path("defaultModel").asText();
    }

    @TempDir
    Path tempDir;

    private ModelListBuilder builder(String storedServerModel, List<GatewayAvailableModelView> hubModels) {
        var store = LlmProviderStore.load(tempDir.resolve("llm-providers.json"), tempDir.resolve("agent.properties"));
        if (storedServerModel != null) store.setServerModel(storedServerModel);
        return new ModelListBuilder(new LLMProviders(), store, null, auth -> hubModels, connectionId -> store.serverModel());
    }

    @Test
    void prefixedStoredModelResolvesToTheServerModelWithoutProviderPrefix() {
        var builder = builder("deepseek/deepseek-v4-flash",
                List.of(serverModel("deepseek-flash"), serverModel("deepseek-v4-flash")));

        assertEquals("deepseek-v4-flash", serverDefaultModel(builder));
    }

    @Test
    void unlistedStoredModelFallsBackToFirstServerModel() {
        var builder = builder("local/only-model", List.of(serverModel("deepseek-flash"), serverModel("gpt-5-mini")));

        assertEquals("deepseek-flash", serverDefaultModel(builder));
    }

    @Test
    void listedStoredModelIsKept() {
        var builder = builder("deepseek-v4-flash",
                List.of(serverModel("deepseek-flash"), serverModel("deepseek-v4-flash")));

        assertEquals("deepseek-v4-flash", serverDefaultModel(builder));
    }

    @Test
    void storedModelIsKeptWhenHubModelsAreUnavailable() {
        var builder = builder("deepseek/deepseek-v4-flash", null);

        assertEquals("deepseek/deepseek-v4-flash", serverDefaultModel(builder));
    }
}
