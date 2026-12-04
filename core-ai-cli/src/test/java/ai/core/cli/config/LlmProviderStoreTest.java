package ai.core.cli.config;

import ai.core.llm.LLMProviderType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * @author stephen
 */
class LlmProviderStoreTest {
    @TempDir
    Path tempDir;

    private Path file() {
        return tempDir.resolve(".core-ai").resolve("llm-providers.json");
    }

    private Path agentProps() {
        return tempDir.resolve(".core-ai").resolve("agent.properties");
    }

    @Test
    void savesAndReloadsAProfileUsingTheDocumentedJsonNames() throws Exception {
        var store = LlmProviderStore.load(file(), agentProps());
        var profile = LlmProviderProfile.preset(LLMProviderType.DEEPSEEK);
        profile.apiKey = "sk-test";
        store.saveProfile(profile);
        store.setDefaultConnection("deepseek");
        store.setServerModel("deepseek-v4-flash");

        var text = Files.readString(file());
        assertTrue(text.contains("\"default\""));
        assertTrue(text.contains("\"version\":2"));
        assertFalse(text.contains("defaultConnection"));

        var reloaded = LlmProviderStore.load(file(), agentProps());
        assertEquals(2, reloaded.version());
        assertEquals("deepseek", reloaded.defaultConnection());
        assertEquals("deepseek-v4-flash", reloaded.serverModel());
        var loaded = reloaded.profile(LLMProviderType.DEEPSEEK).orElseThrow();
        assertEquals("openai-compatible", loaded.protocol);
        assertEquals("https://api.deepseek.com/v1", loaded.baseUrl);
        assertEquals("sk-test", loaded.apiKey);
        assertEquals("deepseek-chat", loaded.defaultModel);
        assertEquals("xhigh", loaded.reasoningEffortMap.get("max"));
        assertEquals("xhigh", loaded.wireEffort("max"));
    }

    @Test
    void readsV1DisguisedMinimaxFixtureWithoutWritingAndBacksUpBeforeFirstV2Write() throws Exception {
        Files.createDirectories(file().getParent());
        var v1Json = """
                {
                  "version": 1,
                  "default": "deepseek",
                  "profiles": [
                    {
                      "id": "deepseek",
                      "type": "deepseek",
                      "label": "Minimax",
                      "baseUrl": "https://api.minimax.cn/v1",
                      "apiKey": "sk-fake-minimax",
                      "models": ["MiniMax-M4", "MiniMax-M3"],
                      "defaultModel": "MiniMax-M4",
                      "reasoningLevels": ["low", "high", "max"],
                      "reasoningEffortMap": {"low": "low", "high": "high", "max": "xhigh"}
                    }
                  ]
                }
                """;
        Files.writeString(file(), v1Json);
        Files.writeString(agentProps(), "deepseek.request.extra_body={\"reasoning_effort\":\"xhigh\"}\n");

        var store = LlmProviderStore.load(file(), agentProps());
        var backup = file().resolveSibling(LlmProviderStore.V1_BACKUP_NAME);

        assertEquals(1, store.version());
        assertFalse(Files.exists(backup));
        assertEquals(v1Json, Files.readString(file()));

        var loaded = store.profile("deepseek").orElseThrow();
        assertEquals("deepseek", loaded.id);
        assertEquals("Minimax", loaded.label);
        assertEquals("openai-compatible", loaded.protocol);
        assertNull(loaded.preset);
        assertEquals("max", loaded.reasoningEffort);

        store.setReasoningEffort("deepseek", "high");

        assertTrue(Files.exists(backup));
        assertEquals(v1Json, Files.readString(backup));
        assertEquals(2, LlmProviderStore.load(file(), agentProps()).version());
        assertEquals("high", LlmProviderStore.load(file(), agentProps()).profile("deepseek").orElseThrow().reasoningEffort);

        store.setReasoningEffort("deepseek", "low");
        assertEquals(v1Json, Files.readString(backup));
    }

    @Test
    void versionLessFileIsReadAsV1AndMigratesLegacyReasoningEffort() throws Exception {
        Files.createDirectories(file().getParent());
        var json = """
                {
                  "default": "deepseek",
                  "profiles": [
                    {
                      "id": "deepseek",
                      "type": "deepseek",
                      "label": "Minimax",
                      "baseUrl": "https://api.minimax.cn/v1",
                      "models": ["MiniMax-M4"],
                      "reasoningLevels": ["low", "high", "max"],
                      "reasoningEffortMap": {"low": "low", "high": "high", "max": "xhigh"}
                    }
                  ]
                }
                """;
        Files.writeString(file(), json);
        Files.writeString(agentProps(), "deepseek.request.extra_body={\"reasoning_effort\":\"xhigh\"}\n");

        var store = LlmProviderStore.load(file(), agentProps());

        assertEquals(1, store.version());
        assertEquals("max", store.profile("deepseek").orElseThrow().reasoningEffort);
        assertEquals(json, Files.readString(file()));
    }

    @Test
    void versionLessFileMigratesGatewayWideReasoningEffortWhenProfileHasNoOverride() throws Exception {
        Files.createDirectories(file().getParent());
        Files.writeString(file(), """
                {
                  "default": "deepseek",
                  "profiles": [
                    {
                      "id": "deepseek",
                      "type": "deepseek",
                      "label": "Minimax",
                      "baseUrl": "https://api.minimax.cn/v1",
                      "models": ["MiniMax-M4"],
                      "reasoningLevels": ["low", "high", "max"],
                      "reasoningEffortMap": {"low": "low", "high": "high", "max": "xhigh"}
                    }
                  ]
                }
                """);
        Files.writeString(agentProps(), "llm.request.extra_body={\"reasoning_effort\":\"max\"}\n");

        var store = LlmProviderStore.load(file(), agentProps());

        assertEquals("max", store.profile("deepseek").orElseThrow().reasoningEffort);
        assertEquals("xhigh", store.profile("deepseek").orElseThrow().wireEffort("max"));
    }

    @Test
    void twoDirectProfilesMinimaxAndDeepseekCoexistAcrossRoundTrips() {
        var store = LlmProviderStore.load(file(), agentProps());
        var minimax = LlmProviderProfile.preset("minimax");
        minimax.apiKey = "sk-fake-mm";
        minimax.models = List.of("MiniMax-M4", "MiniMax-M3");
        minimax.defaultModel = "MiniMax-M4";
        minimax.reasoningLevels = List.of("low", "high", "max");
        minimax.reasoningEffortMap = Map.of("low", "low", "high", "high", "max", "max");
        minimax.reasoningEffort = "high";

        var deepseek = LlmProviderProfile.preset("deepseek");
        deepseek.apiKey = "sk-fake-ds";
        deepseek.reasoningEffort = "max";

        store.addProfile(minimax);
        store.addProfile(deepseek);
        store.setDefaultConnection("minimax");

        var reloaded = LlmProviderStore.load(file(), agentProps());
        assertEquals(2, reloaded.profiles().size());
        assertEquals("minimax", reloaded.defaultConnection());
        var mm = reloaded.profile("minimax").orElseThrow();
        var ds = reloaded.profile("deepseek").orElseThrow();
        assertEquals("https://api.minimax.cn/v1", mm.baseUrl);
        assertEquals("MiniMax-M4", mm.defaultModel);
        assertEquals("high", mm.reasoningEffort);
        assertEquals("max", mm.wireEffort("max"));
        assertEquals("https://api.deepseek.com/v1", ds.baseUrl);
        assertEquals("max", ds.reasoningEffort);
        assertEquals("xhigh", ds.wireEffort("max"));
    }

    @Test
    void replacingTheSameIdKeepsOneProfile() {
        var store = LlmProviderStore.load(file(), agentProps());
        var first = LlmProviderProfile.preset(LLMProviderType.DEEPSEEK);
        first.baseUrl = "https://one.example/v1";
        store.saveProfile(first);
        var second = LlmProviderProfile.preset(LLMProviderType.DEEPSEEK);
        second.baseUrl = "https://two.example/v1";
        store.saveProfile(second);

        assertEquals(1, store.profiles().size());
        assertEquals("https://two.example/v1", store.profiles().getFirst().baseUrl);
    }

    @Test
    void rejectsReservedIdsInvalidSlugsDuplicatesAliasesAndBadConfig() {
        var store = LlmProviderStore.load(file(), agentProps());

        for (var reserved : List.of("server", "litellm", "llm", "llmProvider", "core-ai")) {
            var p = LlmProviderProfile.preset("minimax");
            p.id = reserved;
            assertThrows(IllegalArgumentException.class, () -> store.saveProfile(p), "should reject " + reserved);
        }

        for (var badSlug : List.of("", "-bad", "HasUpper", "has space", "a".repeat(65))) {
            var p = LlmProviderProfile.preset("minimax");
            p.id = badSlug;
            assertThrows(IllegalArgumentException.class, () -> store.saveProfile(p), "should reject " + badSlug);
        }

        var underscored = LlmProviderProfile.preset("minimax");
        underscored.id = "my_gateway";
        store.saveProfile(underscored);
        assertTrue(store.profile("my_gateway").isPresent());

        var badProtocol = LlmProviderProfile.preset("minimax");
        badProtocol.protocol = "anthropic";
        assertThrows(IllegalArgumentException.class, () -> store.saveProfile(badProtocol));

        var badBase = LlmProviderProfile.preset(LLMProviderType.OPENAI);
        badBase.baseUrl = "ftp://x";
        assertThrows(IllegalArgumentException.class, () -> store.saveProfile(badBase));

        var completionsBase = LlmProviderProfile.preset(LLMProviderType.OPENAI);
        completionsBase.baseUrl = "https://api.example.com/v1/chat/completions";
        assertThrows(IllegalArgumentException.class, () -> store.saveProfile(completionsBase));

        var badEffort = LlmProviderProfile.preset("deepseek");
        badEffort.reasoningEffort = "none";
        assertThrows(IllegalArgumentException.class, () -> store.saveProfile(badEffort));

        var deepseek = LlmProviderProfile.preset("deepseek");
        store.addProfile(deepseek);
        assertThrows(IllegalArgumentException.class, () -> store.addProfile(LlmProviderProfile.preset("deepseek")));

        var conflictingAlias = LlmProviderProfile.preset("minimax");
        conflictingAlias.legacyAliases = List.of("deepseek");
        assertThrows(IllegalArgumentException.class, () -> store.saveProfile(conflictingAlias));

        var reservedAlias = LlmProviderProfile.preset("minimax");
        reservedAlias.legacyAliases = List.of("server");
        assertThrows(IllegalArgumentException.class, () -> store.saveProfile(reservedAlias));
    }

    @Test
    void deletingTheDefaultClearsItWithoutRewritingToAnotherProfile() {
        var store = LlmProviderStore.load(file(), agentProps());
        store.saveProfile(LlmProviderProfile.preset("minimax"));
        store.saveProfile(LlmProviderProfile.preset("deepseek"));
        store.setDefaultConnection("minimax");

        store.removeProfile("minimax");

        assertEquals(1, store.profiles().size());
        assertEquals("deepseek", store.profiles().getFirst().id);
        assertNull(store.defaultConnection());
    }

    @Test
    void corruptFileIsTreatedAsEmptyInsteadOfCrashingTheEngine() throws Exception {
        Files.createDirectories(file().getParent());
        Files.writeString(file(), "{not-json");

        var store = LlmProviderStore.load(file(), agentProps());

        assertTrue(store.profiles().isEmpty());
        assertNull(store.defaultConnection());
    }
}
