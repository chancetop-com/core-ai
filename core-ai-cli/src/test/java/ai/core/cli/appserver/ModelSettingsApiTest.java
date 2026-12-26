package ai.core.cli.appserver;

import ai.core.agent.Agent;
import ai.core.api.server.gateway.GatewayAvailableModelView;
import ai.core.bootstrap.PropertiesFileSource;
import ai.core.cli.auth.AuthConfig;
import ai.core.cli.config.LlmProviderProfile;
import ai.core.cli.config.LlmProviderStore;
import ai.core.cli.config.ModelRegistry;
import ai.core.cli.config.ProviderWiring;
import ai.core.llm.LLMProviderConfig;
import ai.core.llm.LLMProviderType;
import ai.core.llm.LLMProviders;
import ai.core.llm.providers.LiteLLMProvider;
import ai.core.session.InProcessAgentSession;
import ai.core.session.transcript.TranscriptMetadata;
import ai.core.session.transcript.TranscriptRecorder;
import ai.core.session.transcript.TranscriptStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * @author stephen
 */
class ModelSettingsApiTest {
    private static final String FAKE_SECRET_KEY = "sk-secret-do-not-leak-9999";
    private static final String FAKE_SERVER_KEY = "coreai-secret-server-8888";

    private static GatewayAvailableModelView serverModel(String id, String upstream) {
        var view = new GatewayAvailableModelView();
        view.modelId = id;
        view.displayName = id;
        view.providerName = upstream;
        view.reasoningEfforts = List.of("low", "high");
        return view;
    }

    @TempDir
    Path tempDir;
    private final AtomicInteger fixtureCounter = new AtomicInteger();

    private AuthConfig signedInAuth() {
        return new AuthConfig("https://uat.example.com", FAKE_SERVER_KEY, "u1", "Stephen", "user",
                "2026-12-04T00:00:00Z", true, false);
    }

    private LlmProviderProfile minimaxProfile() {
        var profile = LlmProviderProfile.preset("minimax");
        profile.apiKey = FAKE_SECRET_KEY;
        profile.models = List.of("MiniMax-M4", "MiniMax-M3");
        profile.defaultModel = "MiniMax-M4";
        profile.reasoningLevels = List.of("low", "high", "max");
        profile.reasoningEffortMap = Map.of("low", "low", "high", "high", "max", "max");
        return profile;
    }

    private void assertNoSecretLeak(String text) {
        assertFalse(text.contains(FAKE_SECRET_KEY), "direct apiKey leaked: " + text);
        assertFalse(text.contains(FAKE_SERVER_KEY), "server apiKey leaked: " + text);
    }

    private Fixture createFixture(boolean signedIn, boolean withMinimax, boolean failServerFetch) {
        var root = tempDir.resolve("fixture-" + fixtureCounter.incrementAndGet());
        var storeFile = root.resolve("llm-providers.json");
        var agentPropsFile = root.resolve("agent.properties");
        var sessionsDir = root.resolve("sessions");
        try {
            Files.createDirectories(sessionsDir);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
        var store = LlmProviderStore.load(storeFile, agentPropsFile);
        if (withMinimax) {
            store.saveProfile(minimaxProfile());
            store.setDefaultConnection("minimax");
        }
        if (signedIn) {
            store.setServerModel("claude-sonnet-4");
        }

        var props = new PropertiesFileSource(new Properties());
        var providers = new LLMProviders();
        LiteLLMProvider liteLLM = null;
        if (signedIn) {
            liteLLM = new LiteLLMProvider(new LLMProviderConfig("claude-sonnet-4", 0.7d, null),
                    "https://uat.example.com/v1/llm-proxy", FAKE_SERVER_KEY);
            providers.addProvider("server", LLMProviderType.LITELLM, liteLLM);
        }
        ProviderWiring.applyProfiles(store, providers, props, null);
        ProviderWiring.applyDefault(store, providers, props, signedIn);

        var modelRegistry = new ModelRegistry(providers, props, store);
        var sessionModels = new EngineSessionModels(providers, store, sessionsDir);
        var liveSessions = new HashMap<String, EngineSession>();
        var authRef = new AtomicReference<AuthConfig>(signedIn ? signedInAuth() : null);
        var access = new MapSessionAccess(liveSessions, sessionModels);

        var deps = new ModelSettingsApi.Deps(providers, liteLLM, store, modelRegistry, props, access,
                authRef::get,
                auth -> {
                    if (failServerFetch) throw new RuntimeException("upstream timeout");
                    return List.of(
                            serverModel("claude-sonnet-4", "Anthropic"),
                            serverModel("deepseek-chat", "DeepSeek"));
                },
                agentPropsFile);
        return new Fixture(new ModelSettingsApi(deps), store, providers, sessionModels, liveSessions,
                authRef, agentPropsFile, sessionsDir);
    }

    @Test
    void modelListReturnsConnectionsWithServerFirstAndFlatModelsCompatible() {
        var f = createFixture(true, true, false);
        var result = f.api.list();
        assertNoSecretLeak(result.toString());

        assertEquals("mixed", result.path("source").asText());
        assertEquals("minimax", result.path("defaultConnectionId").asText());
        var connections = result.path("connections");
        assertEquals(2, connections.size());

        var server = connections.get(0);
        assertEquals("server", server.path("connectionId").asText());
        assertEquals("server", server.path("kind").asText());
        assertEquals("core-ai server", server.path("label").asText());
        assertEquals("uat.example.com", server.path("endpointHost").asText());
        assertEquals("claude-sonnet-4", server.path("defaultModel").asText());
        assertEquals("ready", server.path("status").asText());
        for (var m : server.path("models")) {
            assertEquals("server", m.path("connectionId").asText());
            assertEquals("litellm", m.path("providerType").asText());
            assertEquals("server", m.path("source").asText());
        }

        var direct = connections.get(1);
        assertEquals("minimax", direct.path("connectionId").asText());
        assertEquals("direct", direct.path("kind").asText());
        assertEquals("MiniMax", direct.path("label").asText());
        assertEquals("api.minimax.cn", direct.path("endpointHost").asText());
        assertEquals("MiniMax-M4", direct.path("defaultModel").asText());
        assertEquals("ready", direct.path("status").asText());
        assertEquals(2, direct.path("models").size());
        for (var m : direct.path("models")) {
            assertEquals("minimax", m.path("connectionId").asText());
            assertEquals("minimax", m.path("providerType").asText());
            assertEquals("direct", m.path("source").asText());
        }

        var flat = result.path("models");
        assertEquals(4, flat.size());
        assertEquals("litellm", flat.get(0).path("providerType").asText());
        assertEquals("server", flat.get(0).path("source").asText());
        assertEquals("minimax", flat.get(2).path("providerType").asText());
        assertEquals("direct", flat.get(2).path("source").asText());
    }

    @Test
    void modelListDegradesServerOnlyWhenHubFetchFailsAndHandlesSignedOutOrEmpty() {
        var degraded = createFixture(true, true, true);
        var res = degraded.api.list();
        assertNoSecretLeak(res.toString());
        assertEquals(2, res.path("connections").size());
        assertEquals("degraded", res.path("connections").get(0).path("status").asText());
        assertEquals("ready", res.path("connections").get(1).path("status").asText());

        var signedOut = createFixture(false, true, false);
        var outRes = signedOut.api.list();
        assertEquals(1, outRes.path("connections").size());
        assertEquals("minimax", outRes.path("connections").get(0).path("connectionId").asText());

        var empty = createFixture(false, false, false);
        var emptyRes = empty.api.list();
        assertEquals(0, emptyRes.path("connections").size());
        assertEquals(0, emptyRes.path("models").size());
        assertTrue(emptyRes.path("defaultConnectionId").isNull());
    }

    @Test
    void modelGetReportsStaleFallbackWhenStoredConnectionWasDeleted() {
        var f = createFixture(true, false, false);
        new SessionModelStore(f.sessionsDir).set("sess-old", "MiniMax-M4", "old-minimax");
        var reloadedModels = new EngineSessionModels(f.providers, f.store, f.sessionsDir);
        var deps = new ModelSettingsApi.Deps(f.providers, (LiteLLMProvider) f.providers.getProviderById("server"),
                f.store, new ModelRegistry(f.providers, new PropertiesFileSource(new Properties()), f.store),
                new PropertiesFileSource(new Properties()), new MapSessionAccess(Map.of(), reloadedModels),
                f.authRef::get, auth -> List.of(), f.agentPropsFile);
        var api = new ModelSettingsApi(deps);

        var params = Params.object();
        params.put("sessionId", "sess-old");
        var res = api.get(params);
        assertNoSecretLeak(res.toString());

        assertTrue(res.path("stale").asBoolean());
        assertEquals("connection_missing", res.path("staleReason").asText());
        assertEquals("server", res.path("connectionId").asText());
        assertEquals("litellm", res.path("provider").asText());
        assertEquals("claude-sonnet-4", res.path("model").asText());
        assertEquals("old-minimax", res.path("requestedConnectionId").asText());
        assertEquals("MiniMax-M4", res.path("requestedModel").asText());
        assertEquals("server", res.path("defaultConnectionId").asText());
        assertFalse(res.path("isOverride").asBoolean());
    }

    @Test
    void modelGetMarksUnresolvedLiveProviderAsStale() {
        var f = createFixture(true, true, false);
        var rogueProvider = new LiteLLMProvider(new LLMProviderConfig("rogue-model", 0.7d, null),
                "https://rogue.example/v1", "sk-rogue");
        var agent = Agent.builder().llmProvider(rogueProvider).model("rogue-model").build();
        var runningFlag = new AtomicBoolean(false);
        var session = stubSession(f.sessionsDir, "s-rogue", agent, runningFlag);
        try {
            f.liveSessions.put("s-rogue", session);
            var params = Params.object();
            params.put("sessionId", "s-rogue");
            var res = f.api.get(params);

            assertTrue(res.path("stale").asBoolean());
            assertEquals("provider_unresolved", res.path("staleReason").asText());
            assertEquals("rogue-model", res.path("model").asText());
        } finally {
            session.close();
        }
    }

    @Test
    void modelSetWithSessionIdDoesNotMutateDefaultAndRejectsBusySession() {
        var f = createFixture(true, true, false);
        var agent = Agent.builder()
                .llmProvider(f.providers.getProviderById("minimax"))
                .model("MiniMax-M4")
                .build();
        var busy = new AtomicBoolean(false);
        var session = stubSession(f.sessionsDir, "s1", agent, busy);
        try {
            f.liveSessions.put("s1", session);

            var sessionSet = Params.object();
            sessionSet.put("sessionId", "s1");
            sessionSet.put("connectionId", "server");
            sessionSet.put("model", "claude-sonnet-4");
            var res1 = f.api.set(sessionSet);
            assertNoSecretLeak(res1.toString());
            assertEquals("server", res1.path("connectionId").asText());
            assertEquals("litellm", res1.path("provider").asText());
            assertTrue(res1.path("modelListed").asBoolean());
            assertEquals("minimax", f.store.defaultConnection());

            var getS1 = Params.object();
            getS1.put("sessionId", "s1");
            var s1State = f.api.get(getS1);
            assertEquals("server", s1State.path("connectionId").asText());
            assertTrue(s1State.path("isOverride").asBoolean());
            assertEquals("minimax", s1State.path("defaultConnectionId").asText());

            busy.set(true);
            var busySet = Params.object();
            busySet.put("sessionId", "s1");
            busySet.put("connectionId", "minimax");
            busySet.put("model", "MiniMax-M3");
            var busyErr = assertThrows(RpcException.class, () -> f.api.set(busySet));
            assertEquals("SESSION_BUSY", busyErr.data().path("code").asText());
        } finally {
            session.close();
        }
    }

    @Test
    void modelSetWarnsOnUnlistedModelAndUpdatesGlobalDefaultWithoutSessionId() {
        var f = createFixture(true, true, false);
        var agent = Agent.builder()
                .llmProvider(f.providers.getProviderById("minimax"))
                .model("MiniMax-M4")
                .build();
        var session = stubSession(f.sessionsDir, "s1", agent, new AtomicBoolean(false));
        try {
            f.liveSessions.put("s1", session);

            var unlistedSet = Params.object();
            unlistedSet.put("sessionId", "s1");
            unlistedSet.put("connectionId", "minimax");
            unlistedSet.put("model", "MiniMax-Custom-99");
            var unlistedRes = f.api.set(unlistedSet);
            assertFalse(unlistedRes.path("modelListed").asBoolean());
            assertTrue(unlistedRes.has("warn"));

            var globalSet = Params.object();
            globalSet.put("connectionId", "server");
            globalSet.put("model", "deepseek-chat");
            var globalRes = f.api.set(globalSet);
            assertNoSecretLeak(globalRes.toString());
            assertEquals("server", globalRes.path("connectionId").asText());
            assertEquals("server", f.store.defaultConnection());
            assertEquals("deepseek-chat", f.store.serverModel());
            assertEquals("server", f.providers.getDefaultProviderId());
        } finally {
            session.close();
        }
    }

    @Test
    void directThinkingPersistsToProviderStoreWithoutTouchingAgentProperties() {
        var f = createFixture(true, true, false);

        var getDirect = Params.object();
        getDirect.put("connectionId", "minimax");
        var g1 = f.api.thinkingGet(getDirect);
        assertEquals("off", g1.path("level").asText());
        assertEquals("minimax", g1.path("connectionId").asText());

        var invalidDirect = Params.object();
        invalidDirect.put("connectionId", "minimax");
        invalidDirect.put("level", "none");
        assertThrows(RpcException.class, () -> f.api.thinkingSet(invalidDirect));

        var setDirect = Params.object();
        setDirect.put("connectionId", "minimax");
        setDirect.put("level", "high");
        var s1 = f.api.thinkingSet(setDirect);
        assertNoSecretLeak(s1.toString());
        assertEquals("high", s1.path("level").asText());
        assertEquals("minimax", s1.path("connectionId").asText());
        assertTrue(s1.path("restartRequired").asBoolean());
        assertEquals("high", f.store.profile("minimax").orElseThrow().reasoningEffort);
        assertFalse(Files.exists(f.agentPropsFile));

        var offDirect = Params.object();
        offDirect.put("connectionId", "minimax");
        offDirect.put("level", "off");
        var s2 = f.api.thinkingSet(offDirect);
        assertEquals("off", s2.path("level").asText());
        assertNull(f.store.profile("minimax").orElseThrow().reasoningEffort);
        assertFalse(Files.exists(f.agentPropsFile));
    }

    @Test
    void serverThinkingStillPersistsToLitellmExtraBodyInAgentProperties() throws Exception {
        var f = createFixture(true, true, false);

        var setServer = Params.object();
        setServer.put("connectionId", "server");
        setServer.put("level", "high");
        var s3 = f.api.thinkingSet(setServer);
        assertNoSecretLeak(s3.toString());
        assertEquals("high", s3.path("level").asText());
        assertEquals("server", s3.path("connectionId").asText());
        assertEquals("litellm", s3.path("provider").asText());
        assertTrue(s3.path("restartRequired").asBoolean());

        var propsText = Files.readString(f.agentPropsFile);
        assertTrue(propsText.contains("litellm.request.extra_body"));
        assertFalse(propsText.contains("minimax.request.extra_body"));
        assertNoSecretLeak(propsText);

        var getServer = Params.object();
        getServer.put("connectionId", "server");
        var g2 = f.api.thinkingGet(getServer);
        assertEquals("high", g2.path("level").asText());
        assertEquals("server", g2.path("connectionId").asText());
        assertNotNull(g2);
    }

    @Test
    void thinkingOfOneModelAppliesWithoutARestart() {
        var f = createFixture(true, true, false);
        f.api.list();
        var set = Params.object();
        set.put("connectionId", "minimax");
        set.put("model", "MiniMax-M4");
        set.put("level", "high");
        var applied = f.api.thinkingSet(set);
        assertEquals("high", applied.path("level").asText());
        assertEquals("MiniMax-M4", applied.path("model").asText());
        assertFalse(applied.path("restartRequired").asBoolean());
        assertNull(f.store.profile("minimax").orElseThrow().reasoningEffort);

        var get = Params.object();
        get.put("connectionId", "minimax");
        get.put("model", "MiniMax-M3");
        assertEquals("off", f.api.thinkingGet(get).path("level").asText());
        get.put("model", "MiniMax-M4");
        assertEquals("high", f.api.thinkingGet(get).path("level").asText());

        set.put("connectionId", "server");
        set.put("model", "deepseek-chat");
        set.put("level", "max");
        assertThrows(RpcException.class, () -> f.api.thinkingSet(set));
        set.put("level", "low");
        assertEquals("low", f.api.thinkingSet(set).path("level").asText());
        assertFalse(Files.exists(f.agentPropsFile));
    }

    private EngineSession stubSession(Path sessionsDir, String id, Agent agent, AtomicBoolean runningFlag) {
        var store = TranscriptStore.open(sessionsDir, id);
        var recorder = new TranscriptRecorder(store,
                new TranscriptMetadata(sessionsDir.toString(), "test", "desktop", agent::getModel, null),
                () -> 0, record -> { });
        var inProcess = new InProcessAgentSession(id, agent, true, null, false, recorder);
        return new EngineSession(id, agent, inProcess, null, recorder) {
            @Override
            public boolean running() {
                return runningFlag.get();
            }
        };
    }

    private static final class MapSessionAccess implements ModelSessionAccess {
        private final Map<String, EngineSession> liveSessions;
        private final EngineSessionModels sessionModels;

        private MapSessionAccess(Map<String, EngineSession> liveSessions, EngineSessionModels sessionModels) {
            this.liveSessions = liveSessions;
            this.sessionModels = sessionModels;
        }

        @Override
        public EngineSession find(String sessionId) {
            return liveSessions.get(sessionId);
        }

        @Override
        public SessionModelStore.Entry storedModel(String sessionId) {
            return sessionModels.stored(sessionId);
        }

        @Override
        public EngineSessionModels.ResolvedConnection resolveStoredConnection(SessionModelStore.Entry entry) {
            return sessionModels.resolveStoredConnection(entry);
        }

        @Override
        public List<String> applyModel(String model, String connectionId, String sessionId) {
            List<EngineSession> targets;
            if (sessionId == null) {
                targets = List.copyOf(liveSessions.values());
            } else {
                var session = liveSessions.get(sessionId);
                targets = session == null ? List.of() : List.of(session);
            }
            return sessionModels.applyModel(targets, model, connectionId, sessionId);
        }
    }

    private record Fixture(ModelSettingsApi api, LlmProviderStore store, LLMProviders providers,
                           EngineSessionModels sessionModels, Map<String, EngineSession> liveSessions,
                           AtomicReference<AuthConfig> authRef, Path agentPropsFile, Path sessionsDir) {
    }
}
