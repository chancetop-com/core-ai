package ai.core.cli.config;

import ai.core.bootstrap.BootstrapResult;
import ai.core.bootstrap.PropertiesFileSource;
import ai.core.cli.antigravity.AntigravityChats;
import ai.core.llm.LLMProviderConfig;
import ai.core.llm.LLMProviderType;
import ai.core.llm.LLMProviders;
import ai.core.llm.providers.ChatGptPlanProvider;
import ai.core.llm.providers.LiteLLMProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.InetSocketAddress;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

/**
 * @author stephen
 */
class ProviderWiringTest {
    @TempDir
    Path tempDir;

    private LlmProviderStore store() {
        return LlmProviderStore.load(tempDir.resolve("llm-providers.json"), tempDir.resolve("agent.properties"));
    }

    private void addLitellm(LLMProviders providers) {
        providers.addProvider(LLMProviderType.LITELLM,
                new LiteLLMProvider(new LLMProviderConfig("server-model", 0.7d, null), "http://localhost:4000", "k"));
    }

    private void addServer(LLMProviders providers) {
        providers.addProvider("server", LLMProviderType.LITELLM,
                new LiteLLMProvider(new LLMProviderConfig("server-model", 0.7d, null), "http://localhost:4000", "k"));
    }

    @Test
    void profilesOverrideLegacyProvidersAndUseTheirOwnDefaultModel() {
        var store = store();
        var profile = LlmProviderProfile.preset(LLMProviderType.DEEPSEEK);
        profile.defaultModel = "deepseek-reasoner";
        store.saveProfile(profile);

        var providers = new LLMProviders();
        var props = new PropertiesFileSource(new Properties());
        ProviderWiring.applyProfiles(store, providers, props, null);

        var provider = providers.getProvider(LLMProviderType.DEEPSEEK);
        assertNotNull(provider);
        assertEquals("deepseek-reasoner", provider.config.getModel());
        assertNull(provider.config.getMultiModalModel());
    }

    @Test
    void antigravityIsOnlyAConnectionForChats() {
        var store = store();
        var antigravity = LlmProviderProfile.preset("custom");
        antigravity.id = "antigravity";
        antigravity.protocol = LlmProviderProfile.PROTOCOL_ANTIGRAVITY;
        antigravity.baseUrl = "https://antigravity.google";
        antigravity.models = List.of("gemini-4-neon-high");
        store.saveProfile(antigravity);
        var props = new PropertiesFileSource(new Properties());

        var terminal = new LLMProviders();
        ProviderWiring.applyProfiles(store, terminal, props, null);
        assertNull(terminal.getProviderById("antigravity"), "the terminal does not offer it");

        var engine = new LLMProviders();
        AntigravityChats.register(store, engine);
        assertEquals("antigravity", ProviderWiring.resolveDefaultConnection(store, engine, props, false), "nothing else is there");
        assertEquals(List.of(), new ModelRegistry(engine, props, store).getAllModels(), "subagents must not pick its models");

        store.saveProfile(LlmProviderProfile.preset(LLMProviderType.DEEPSEEK));
        store.setDefaultConnection("antigravity");
        ProviderWiring.applyProfiles(store, engine, props, null);
        assertEquals("deepseek", ProviderWiring.resolveDefaultConnection(store, engine, props, false));
    }

    @Test
    void multipleNamedProfilesRegisterIndependentlyAndInjectReasoningEffortPerProfile() {
        var store = store();
        var minimax = LlmProviderProfile.preset("minimax");
        minimax.models = List.of("MiniMax-M4");
        minimax.defaultModel = "MiniMax-M4";
        minimax.reasoningEffort = null;
        store.saveProfile(minimax);

        var deepseek = LlmProviderProfile.preset("deepseek");
        deepseek.reasoningEffort = "max";
        store.saveProfile(deepseek);

        var properties = new Properties();
        properties.setProperty("llm.request.extra_body", "{\"reasoning_effort\":\"max\",\"top_p\":0.8}");
        properties.setProperty("deepseek.request.extra_body", "{\"reasoning_effort\":\"low\",\"top_p\":0.9}");
        properties.setProperty("minimax.request.extra_body", "{\"reasoning_effort\":\"high\"}");
        var props = new PropertiesFileSource(properties);

        var providers = new LLMProviders();
        ProviderWiring.applyProfiles(store, providers, props, null);

        var mmProvider = providers.getProviderById("minimax");
        var dsProvider = providers.getProviderById("deepseek");
        assertNotNull(mmProvider);
        assertNotNull(dsProvider);
        assertEquals("MiniMax-M4", mmProvider.config.getModel());

        @SuppressWarnings("unchecked")
        var mmExtra = (Map<String, Object>) mmProvider.config.getRequestExtraBody();
        assertFalse(mmExtra != null && mmExtra.containsKey("reasoning_effort"));

        @SuppressWarnings("unchecked")
        var dsExtra = (Map<String, Object>) dsProvider.config.getRequestExtraBody();
        assertEquals("xhigh", dsExtra.get("reasoning_effort"));
        assertEquals(0.9, dsExtra.get("top_p"));
    }

    @Test
    void defaultConnectionMatrixMatchesAuthoritativeOrder() {
        var props = new PropertiesFileSource(new Properties());

        // 1. default=minimax, signedIn=true, profiles=[minimax] -> minimax
        var store = store();
        var minimax = LlmProviderProfile.preset("minimax");
        minimax.defaultModel = "MiniMax-M4";
        store.saveProfile(minimax);
        store.setDefaultConnection("minimax");
        var providers = new LLMProviders();
        addServer(providers);
        ProviderWiring.applyProfiles(store, providers, props, null);
        assertEquals("minimax", ProviderWiring.resolveDefaultConnection(store, providers, props, true));

        // 2. default=server, signedIn=true, profiles=[minimax] -> server
        store.setDefaultConnection("server");
        assertEquals("server", ProviderWiring.resolveDefaultConnection(store, providers, props, true));

        // 3. default=server, signedIn=false, profiles=[minimax] -> minimax (fallback, no file rewrite)
        assertEquals("minimax", ProviderWiring.resolveDefaultConnection(store, providers, props, false));
        assertEquals("server", store.defaultConnection());

        // 4. default=null, signedIn=true, profiles=[minimax] -> minimax (first direct beats server)
        store.setDefaultConnection(null);
        assertEquals("minimax", ProviderWiring.resolveDefaultConnection(store, providers, props, true));

        // 5. default=null, signedIn=false, profiles=[minimax] -> minimax
        assertEquals("minimax", ProviderWiring.resolveDefaultConnection(store, providers, props, false));

        // 6. default=null, signedIn=true, profiles=[] -> server
        var emptyStore = LlmProviderStore.load(tempDir.resolve("empty.json"), tempDir.resolve("agent.properties"));
        var serverOnly = new LLMProviders();
        addServer(serverOnly);
        assertEquals("server", ProviderWiring.resolveDefaultConnection(emptyStore, serverOnly, props, true));

        // 7. default=server, signedIn=false, profiles=[], no providers -> null
        var none = new LLMProviders();
        emptyStore.setDefaultConnection("server");
        assertNull(ProviderWiring.resolveDefaultConnection(emptyStore, none, props, false));

        // 8. default=null, signedIn=false, profiles=[], no providers -> null
        emptyStore.setDefaultConnection(null);
        assertNull(ProviderWiring.resolveDefaultConnection(emptyStore, none, props, false));
    }

    @Test
    void applyDefaultSetsDefaultProviderIdAndCompatibleType() {
        var store = store();
        var minimax = LlmProviderProfile.preset("minimax");
        minimax.defaultModel = "MiniMax-M4";
        store.saveProfile(minimax);
        store.setDefaultConnection("minimax");

        var providers = new LLMProviders();
        var props = new PropertiesFileSource(new Properties());
        ProviderWiring.applyProfiles(store, providers, props, null);
        ProviderWiring.applyDefault(store, providers, props, false);

        assertEquals("minimax", providers.getDefaultProviderId());
        assertSame(providers.getProviderById("minimax"), providers.getDefaultProvider());
    }

    @Test
    void refreshAliasesHandlesMissingTypesWithoutThrowing() {
        var store = store();
        var minimax = LlmProviderProfile.preset("minimax");
        minimax.defaultModel = "MiniMax-M4";
        store.saveProfile(minimax);

        var result = new BootstrapResult();
        result.llmProviders = new LLMProviders();
        ProviderWiring.apply(store, result, new PropertiesFileSource(new Properties()));

        assertNotNull(result.llmProviders.getProviderById("minimax"));
        assertNull(result.deepSeekProvider);
        assertNull(result.openAIProvider);
        assertNull(result.openRouterProvider);
    }

    @Test
    void defaultConnectionPrefersTheStoredProfile() {
        var store = store();
        store.saveProfile(LlmProviderProfile.preset(LLMProviderType.DEEPSEEK));
        store.setDefaultConnection("deepseek");
        var providers = new LLMProviders();
        addLitellm(providers);
        ProviderWiring.applyProfiles(store, providers, new PropertiesFileSource(new Properties()), null);

        assertEquals(LLMProviderType.DEEPSEEK, ProviderWiring.resolveDefaultType(store, providers,
                new PropertiesFileSource(new Properties()), true));
    }

    @Test
    void serverConnectionUsesLitellmWhenSignedIn() {
        var store = store();
        store.saveProfile(LlmProviderProfile.preset(LLMProviderType.DEEPSEEK));
        store.setDefaultConnection("server");
        var providers = new LLMProviders();
        addLitellm(providers);
        ProviderWiring.applyProfiles(store, providers, new PropertiesFileSource(new Properties()), null);

        assertEquals(LLMProviderType.LITELLM, ProviderWiring.resolveDefaultType(store, providers,
                new PropertiesFileSource(new Properties()), true));
    }

    @Test
    void legacyActiveProviderStillWorksWhenNoDefaultIsStored() {
        var store = store();
        store.saveProfile(LlmProviderProfile.preset(LLMProviderType.DEEPSEEK));
        var providers = new LLMProviders();
        addLitellm(providers);
        var properties = new Properties();
        properties.setProperty("active.provider", "litellm");
        var props = new PropertiesFileSource(properties);
        ProviderWiring.applyProfiles(store, providers, props, null);

        assertEquals(LLMProviderType.LITELLM,
                ProviderWiring.resolveDefaultType(store, providers, props, false));
    }

    @Test
    void firstProfileWinsWhenTheStoreHasNoDefault() {
        var store = store();
        store.saveProfile(LlmProviderProfile.preset(LLMProviderType.OPENROUTER));
        store.saveProfile(LlmProviderProfile.preset(LLMProviderType.DEEPSEEK));
        var providers = new LLMProviders();
        addLitellm(providers);
        ProviderWiring.applyProfiles(store, providers, new PropertiesFileSource(new Properties()), null);

        assertEquals(LLMProviderType.OPENROUTER, ProviderWiring.resolveDefaultType(store, providers,
                new PropertiesFileSource(new Properties()), true));
    }

    @Test
    void aChatGptPlanGetsItsOwnTransportAndTheSystemProxy() {
        var profile = new LlmProviderProfile();
        profile.id = "chatgpt";
        profile.protocol = LlmProviderProfile.PROTOCOL_CHATGPT_PLAN;
        profile.baseUrl = "https://api.openai.com/v1";
        profile.models = new ArrayList<>(List.of("gpt-6.1-sol"));
        LlmProviderValidator.validate(profile, List.of(), true);
        var file = tempDir.resolve("plan-providers.json");
        LlmProviderStore.load(file).saveProfile(profile);
        var providers = new LLMProviders();
        ProviderWiring.applyProfiles(LlmProviderStore.load(file), providers, new PropertiesFileSource(new Properties()), null);

        var provider = providers.getProviderById("chatgpt");
        assertInstanceOf(ChatGptPlanProvider.class, provider);
        assertFalse(provider.chargesPerToken());
        assertEquals("gpt-6.1-sol", provider.config.getModel());

        assertEquals(InetSocketAddress.createUnresolved("proxy.corp", 8080), ProviderWiring.openAiProxy("proxy.corp:8080"));
        for (var address : new String[]{null, "", "proxy.corp", ":80", "proxy.corp:x", "proxy.corp:99999"}) assertNull(ProviderWiring.openAiProxy(address));
    }
}
