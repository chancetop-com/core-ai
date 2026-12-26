package ai.core.cli.config;

import ai.core.bootstrap.PropertiesFileSource;
import ai.core.llm.LLMProviderConfig;
import ai.core.llm.LLMProviderType;
import ai.core.llm.LLMProviders;
import ai.core.llm.providers.LiteLLMProvider;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * @author xander
 */
class ModelThinkingTest {
    private static final Map<String, List<String>> SERVER_MODELS = Map.of(
            "gpt", List.of("none", "low", "medium", "high", "xhigh"),
            "small", List.of("low", "medium"),
            "fixed", List.of("none"));

    @TempDir
    Path tempDir;
    private Path file;
    private Path agentProperties;
    private LlmProviderStore store;
    private LLMProviders providers;
    private ModelThinking thinking;

    @BeforeEach
    void setUp() {
        file = tempDir.resolve("llm-providers.json");
        agentProperties = tempDir.resolve("agent.properties");
        store = LlmProviderStore.load(file, agentProperties);
        var profile = LlmProviderProfile.preset("deepseek");
        profile.models = List.of("chat", "reasoner", "mini");
        profile.modelReasoningLevels = Map.of("mini", List.of("low"));
        store.saveProfile(profile);
        start();
    }

    /** What an engine does when it starts. */
    private void start() {
        store = LlmProviderStore.load(file, agentProperties);
        providers = new LLMProviders();
        providers.addProvider("server", LLMProviderType.LITELLM,
                new LiteLLMProvider(new LLMProviderConfig("gpt", 0.7d, null), "https://server.example.com", "key"));
        ProviderWiring.applyProfiles(store, providers, new PropertiesFileSource(new Properties()), null);
        thinking = new ModelThinking(store, providers, agentProperties, SERVER_MODELS::get);
    }

    private Object sent(String connectionId, String model) {
        return providers.getProviderById(connectionId).config.resolveExtraBody(model) instanceof Map<?, ?> body
                ? body.get("reasoning_effort") : null;
    }

    @Test
    void eachModelKeepsItsOwnLevelAndItAppliesAtOnce() {
        assertEquals("max", thinking.pick("deepseek", "chat", "max"));

        assertEquals("xhigh", sent("deepseek", "chat"));
        assertNull(sent("deepseek", "reasoner"));
        assertEquals("off", thinking.level("deepseek", "reasoner"));

        start();
        assertEquals("max", thinking.level("deepseek", "chat"));
        assertEquals("xhigh", sent("deepseek", "chat"));
    }

    @Test
    void offLeavesTheChoiceToTheModelWhateverTheConnectionSays() {
        store.updateReasoningEffort("deepseek", "high");
        start();
        assertEquals("high", thinking.level("deepseek", "chat"));
        assertEquals("high", sent("deepseek", "chat"));

        assertEquals("off", thinking.pick("deepseek", "chat", "off"));
        assertNull(sent("deepseek", "chat"));
        assertEquals("high", sent("deepseek", "reasoner"));
    }

    @Test
    void levelAModelDoesNotTakeIsNeitherOfferedNorSent() {
        store.updateReasoningEffort("deepseek", "max");
        start();

        assertEquals(List.of("low"), thinking.levels("deepseek", "mini"));
        assertEquals("off", thinking.level("deepseek", "mini"));
        assertNull(sent("deepseek", "mini"));
        assertThrows(IllegalArgumentException.class, () -> thinking.pick("deepseek", "mini", "max"));
    }

    @Test
    void pickedLevelThatWasWithdrawnFallsBackToTheModel() {
        thinking.pick("deepseek", "chat", "max");
        var profile = store.profile("deepseek").orElseThrow();
        profile.modelReasoningLevels = Map.of("chat", List.of("low", "high"));
        store.saveProfile(profile);

        assertEquals("off", thinking.level("deepseek", "chat"));
        assertNull(sent("deepseek", "chat"));
    }

    @Test
    void engineOfAnotherProjectPicksUpAChange() {
        var other = LlmProviderStore.load(file, agentProperties);
        other.setThinkingLevel("deepseek", "chat", "low");

        assertNull(sent("deepseek", "chat"));
        assertEquals("low", thinking.level("deepseek", "chat"));
        assertEquals("low", sent("deepseek", "chat"));
    }

    @Test
    void serverModelOffersOnlyLevelsTheServerCanTellApart() {
        assertEquals(List.of("low", "high", "xhigh"), thinking.levels("server", "gpt"));
        assertEquals(List.of("low", "medium"), thinking.levels("server", "small"));
        assertEquals(List.of(), thinking.levels("server", "fixed"));
        assertEquals(List.of("none", "low", "high", "max"), thinking.levels("server", "unknown"));

        assertEquals("xhigh", thinking.pick("server", "gpt", "xhigh"));
        assertEquals("max", sent("server", "gpt"));
        assertEquals("medium", thinking.pick("server", "small", "medium"));
        assertEquals("high", sent("server", "small"));
        assertNull(sent("server", "unknown"));
    }

    @Test
    void serverConnectionIsTheSameUnderItsOldName() {
        thinking.pick("litellm", "gpt", "low");
        assertEquals("low", thinking.level("server", "gpt"));
        assertEquals("low", sent("server", "gpt"));
    }

    @Test
    void levelSavedForTheWholeServerConnectionIsStillShown() throws IOException {
        Files.writeString(agentProperties, "litellm.request.extra_body={\"reasoning_effort\":\"max\"}\n");

        assertEquals("xhigh", thinking.level("server", "gpt"));
        assertEquals("medium", thinking.level("server", "small"));
        assertEquals("max", thinking.level("server", "unknown"));
    }

    @Test
    void fileThatCannotBeReadIsNotWrittenOver() throws IOException {
        thinking.pick("deepseek", "chat", "low");
        var broken = Files.readString(file).replaceFirst("\\{", "{,");
        Files.writeString(file, broken);

        assertThrows(IllegalStateException.class, () -> thinking.pick("deepseek", "chat", "max"));
        assertEquals(broken, Files.readString(file));
        assertEquals("low", thinking.level("deepseek", "chat"), "goes on with what it knows");
        assertEquals("low", sent("deepseek", "chat"));
    }

    @Test
    void otherNamesOfAStandardLevelAreUnderstood() {
        assertEquals("high", thinking.pick("server", "unknown", "Medium"));
        assertThrows(IllegalArgumentException.class, () -> thinking.pick("server", "unknown", "a lot"));
    }

    @Test
    void storeWithoutLevelsFromAnOlderVersionLoads() throws IOException {
        Files.writeString(file, "{\"version\":2,\"profiles\":[{\"id\":\"old\",\"baseUrl\":\"https://example.com/v1\",\"models\":[\"m\"]}]}");
        start();
        assertEquals("off", thinking.level("old", "m"));
        thinking.pick("old", "m", "high");
        assertTrue(Files.readString(file).contains("\"thinkingLevels\":{\"old\":{\"m\":\"high\"}}"));
    }
}
