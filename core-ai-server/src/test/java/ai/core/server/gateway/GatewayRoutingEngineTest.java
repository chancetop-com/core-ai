package ai.core.server.gateway;

import ai.core.api.server.gateway.GatewayRoutingConstants;
import ai.core.server.domain.GatewayModelConfig;
import ai.core.server.domain.GatewayPlaneRule;
import ai.core.server.domain.GatewayProviderConfig;
import ai.core.tool.tools.MediaModelHint;
import core.framework.web.exception.BadRequestException;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GatewayRoutingEngineTest {
    @Test
    void defaultChatModelIdPrefersMarkedDefault() {
        var engine = engine(List.of(model("a", false, 100), model("b", true, 200), model("c", false, 300)));

        assertEquals("b", engine.defaultChatModelId(GatewayTrafficPlane.AGENT));
    }

    @Test
    void defaultChatModelIdFallsBackToHighestPriority() {
        var engine = engine(List.of(model("a", false, 100), model("b", false, 200)));

        assertEquals("a", engine.defaultChatModelId(GatewayTrafficPlane.AGENT));
    }

    @Test
    void defaultChatModelIdIgnoresDisabledAndNonChatModels() {
        var disabled = model("disabled", true, 100);
        disabled.enabled = Boolean.FALSE;
        var videoOnly = model("video-only", false, 200);
        videoOnly.endpointTypes = List.of("video.generations");
        var engine = engine(List.of(disabled, videoOnly, model("fallback", false, 300)));

        assertEquals("fallback", engine.defaultChatModelId(GatewayTrafficPlane.AGENT));
    }

    @Test
    void defaultChatModelIdAcceptsResponsesOnlyModel() {
        var responsesOnly = model("gpt-6.1-sol", false, 100);
        responsesOnly.endpointTypes = List.of("responses");

        assertEquals("gpt-6.1-sol", engine(List.of(responsesOnly)).defaultChatModelId(GatewayTrafficPlane.AGENT));
    }

    @Test
    void defaultChatModelIdReturnsNullWhenNoChatModel() {
        var videoOnly = model("video-only", false, 100);
        videoOnly.endpointTypes = List.of("video.generations");
        var engine = engine(List.of(videoOnly));

        assertNull(engine.defaultChatModelId(GatewayTrafficPlane.AGENT));
    }

    @Test
    void defaultChatModelIdRestrictsToOfficialPoolWhenPolicyEnabledAndReloadsOnInvalidate() {
        var coding = provider(null);
        coding.id = "coding-1";
        coding.name = "neolink";
        coding.pool = GatewayRoutingConstants.POOL_CODING;
        coding.poolPriority = 10L;

        var official = provider(null);
        official.id = "official-1";
        official.name = "official";
        official.pool = GatewayRoutingConstants.POOL_OFFICIAL;
        official.poolPriority = 100L;

        var codingDefault = model("coding-only", true, 10);
        codingDefault.providerId = coding.id;
        var officialModel = model("official-chat", false, 200);
        officialModel.providerId = official.id;

        var policy = GatewayRoutingPolicyService.defaultPolicyConfig();
        policy.enabled = Boolean.FALSE;

        var engine = new GatewayRoutingEngine();
        engine.providerStore = GatewayStoreTestSupport.providerStore(List.of(coding, official));
        engine.modelStore = GatewayStoreTestSupport.modelStore(List.of(codingDefault, officialModel));
        engine.policyStore = GatewayStoreTestSupport.policyStore(policy);

        // Policy disabled: matches legacy behavior (marked default wins regardless of pool)
        assertEquals("coding-only", engine.defaultChatModelId(GatewayTrafficPlane.AGENT));

        // Enable policy and invalidate snapshot: AGENT now resolves only from official pool
        var enabledPolicy = GatewayRoutingPolicyService.defaultPolicyConfig();
        enabledPolicy.enabled = Boolean.TRUE;
        engine.policyStore.save(enabledPolicy);
        engine.invalidate();

        assertEquals("official-chat", engine.defaultChatModelId(GatewayTrafficPlane.AGENT));
    }

    @Test
    void defaultChatModelIdPrefersRuleDefaultInOfficialPoolWhenPolicyEnabled() {
        var official = provider(null);
        official.id = "official-1";
        official.name = "official";
        official.pool = GatewayRoutingConstants.POOL_OFFICIAL;

        var firstOfficial = model("official-first", true, 100);
        firstOfficial.providerId = official.id;
        var secondOfficial = model("official-second", false, 300);
        secondOfficial.providerId = official.id;

        var customPolicy = GatewayRoutingPolicyService.defaultPolicyConfig();
        customPolicy.enabled = Boolean.TRUE;
        var agentRule = new GatewayPlaneRule();
        agentRule.plane = GatewayRoutingConstants.PLANE_AGENT;
        agentRule.primaryPools = List.of(GatewayRoutingConstants.POOL_OFFICIAL);
        agentRule.overflowEnabled = Boolean.FALSE;
        agentRule.overflowPools = List.of();
        agentRule.defaultChatModelId = "official-second";
        customPolicy.planes = List.of(customPolicy.planes.getFirst(), agentRule);

        var engine = new GatewayRoutingEngine();
        engine.providerStore = GatewayStoreTestSupport.providerStore(List.of(official));
        engine.modelStore = GatewayStoreTestSupport.modelStore(List.of(firstOfficial, secondOfficial));
        engine.policyStore = GatewayStoreTestSupport.policyStore(customPolicy);

        assertEquals("official-second", engine.defaultChatModelId(GatewayTrafficPlane.AGENT));
    }

    @Test
    void mediaModelHintsExcludeDisabledModels() {
        var enabled = model("gemini-3.1-flash-image", false, 100);
        enabled.endpointTypes = List.of("image.generations");
        var disabled = model("gpt-image-2", false, 200);
        disabled.endpointTypes = List.of("image.generations");
        disabled.enabled = Boolean.FALSE;
        var unset = model("seedream-5-pro", false, 300);
        unset.endpointTypes = List.of("image.generations");
        unset.enabled = null;
        var engine = engine(List.of(enabled, disabled, unset));

        var hints = engine.mediaModelHints(GatewayEndpointType.IMAGE_GENERATION);

        assertEquals(List.of("gemini-3.1-flash-image", "seedream-5-pro"),
                hints.stream().map(MediaModelHint::modelId).toList());
    }

    @Test
    void explicitMediaModelHintsExcludeModelsWithoutEndpointTypes() {
        var image = model("gpt-image-2", false, 100);
        image.endpointTypes = List.of("image.generations");
        var legacy = model("legacy-chat", false, 200);
        legacy.endpointTypes = null;
        var engine = engine(List.of(image, legacy));

        assertEquals(List.of("gpt-image-2"),
                engine.explicitMediaModelHints(GatewayEndpointType.IMAGE_GENERATION).stream()
                        .map(MediaModelHint::modelId).toList());
        assertEquals(List.of("gpt-image-2", "legacy-chat"),
                engine.mediaModelHints(GatewayEndpointType.IMAGE_GENERATION).stream()
                        .map(MediaModelHint::modelId).toList());
    }

    @Test
    void decisionModelHintsListOnlyExplicitDecisionModelsAndDedupeFailoverRows() {
        var primary = model("decision-1", false, 100);
        primary.endpointTypes = List.of("decision");
        var backup = model("decision-1", false, 200);
        backup.id = "decision-1-backup";
        backup.endpointTypes = List.of("decision");
        var chat = model("gpt-6.1-sol", false, 150);
        chat.endpointTypes = List.of("chat.completions");
        var engine = engine(List.of(primary, backup, chat));

        var hints = engine.decisionModelHints();

        assertEquals(List.of("decision-1"), hints.stream().map(ai.core.decision.DecisionModelHint::modelId).toList());
        assertEquals("decision-1", hints.getFirst().upstreamModel());
    }

    @Test
    void defaultDecisionModelIsUsedWhenNoDecisionModelIsRegistered() {
        var provider = provider(null);
        provider.defaultDecisionModel = "Decision-1";
        var engine = new GatewayRoutingEngine();
        engine.providerStore = GatewayStoreTestSupport.providerStore(List.of(provider));
        engine.modelStore = GatewayStoreTestSupport.modelStore(List.of());

        var route = engine.route(null, GatewayEndpointType.DECISION);

        assertEquals("Decision-1", route.upstreamModel());
        assertTrue(engine.hasDecisionModel());
    }

    @Test
    void hasDecisionModelIgnoresLegacyChatModelsWithoutEndpointTypes() {
        var legacyChat = model("legacy-gpt", false, 100);
        legacyChat.endpointTypes = null;
        var engine = engine(List.of(legacyChat));

        assertFalse(engine.hasDecisionModel());
        assertThrows(BadRequestException.class, () -> engine.route(null, GatewayEndpointType.DECISION));
    }

    @Test
    void routeRejectsDisabledModelInsteadOfFallingBackToTheProviderPrefix() {
        var disabled = model("gemini-3.1-flash-image", false, 100);
        disabled.endpointTypes = List.of("image.generations");
        disabled.enabled = Boolean.FALSE;
        var engine = engine(List.of(disabled), "gemini-");

        var error = assertThrows(BadRequestException.class,
                () -> engine.route("gemini-3.1-flash-image", GatewayEndpointType.IMAGE_GENERATION));

        assertEquals("gateway model is disabled: gemini-3.1-flash-image", error.getMessage());
        assertTrue(engine.isDisabled("gemini-3.1-flash-image"));
        assertFalse(engine.isDisabled("never-registered"));
    }

    @Test
    void routeResolvesPrefixedProviderModelFormat() {
        var engine = engine(List.of(model("deepseek-v4-flash", false, 100)), "deepseek/");

        var route = engine.route("deepseek/deepseek-v4-flash", GatewayEndpointType.CHAT_COMPLETIONS);

        assertEquals("deepseek-v4-flash", route.upstreamModel());
        assertEquals("provider-1", route.provider().name);
    }

    @Test
    void routePrefersExactModelIdOverPrefixedFormat() {
        var exact = model("deepseek/deepseek-v4-flash", false, 100);
        exact.upstreamModel = "exact-upstream";
        var engine = engine(List.of(exact, model("deepseek-v4-flash", false, 200)), "deepseek/");

        var route = engine.route("deepseek/deepseek-v4-flash", GatewayEndpointType.CHAT_COMPLETIONS);

        assertEquals("exact-upstream", route.upstreamModel());
    }

    @Test
    void routePrefixedFormatWithWrongProviderPrefixIsRejected() {
        var engine = engine(List.of(model("deepseek-v4-flash", false, 100)), "deepseek/");

        assertThrows(BadRequestException.class,
            () -> engine.route("azure/deepseek-v4-flash", GatewayEndpointType.CHAT_COMPLETIONS));
    }

    @Test
    void routePrefixedFormatRespectsEndpointSupport() {
        var videoOnly = model("deepseek-v4-flash", false, 100);
        videoOnly.endpointTypes = List.of("video.generations");
        var engine = engine(List.of(videoOnly), "deepseek/");

        assertThrows(BadRequestException.class,
            () -> engine.route("deepseek/deepseek-v4-flash", GatewayEndpointType.CHAT_COMPLETIONS));
    }

    @Test
    void messagesEndpointRoutesBothChatAndMessagesModels() {
        var chat = model("deepseek-chat", false, 100);
        var messages = model("claude-sonnet", false, 200);
        messages.endpointTypes = List.of("messages");
        var engine = engine(List.of(chat, messages));

        assertEquals("deepseek-chat", engine.route("deepseek-chat", GatewayEndpointType.MESSAGES).upstreamModel());
        assertEquals("claude-sonnet", engine.route("claude-sonnet", GatewayEndpointType.MESSAGES).upstreamModel());
    }

    @Test
    void messagesFallbackRoutesUnregisteredModels() {
        var fallback = model("deepseek-flash", false, 100);
        fallback.messagesFallback = Boolean.TRUE;
        var engine = engine(List.of(fallback, model("gpt-6", false, 200)));

        var route = engine.route("claude-sonnet-4-6", GatewayEndpointType.MESSAGES);

        assertEquals("deepseek-flash", route.upstreamModel());
        assertEquals("deepseek-flash", route.model().modelId);
    }

    @Test
    void messagesFallbackDoesNotApplyToOtherEndpoints() {
        var fallback = model("deepseek-flash", false, 100);
        fallback.messagesFallback = Boolean.TRUE;
        var engine = engine(List.of(fallback));

        assertThrows(BadRequestException.class, () -> engine.route("claude-sonnet-4-6", GatewayEndpointType.CHAT_COMPLETIONS));
    }

    @Test
    void messagesFallbackDoesNotServeDisabledModels() {
        var fallback = model("deepseek-flash", false, 100);
        fallback.messagesFallback = Boolean.TRUE;
        var disabled = model("claude-sonnet-4-6", false, 200);
        disabled.enabled = Boolean.FALSE;
        var engine = engine(List.of(fallback, disabled));

        assertThrows(BadRequestException.class, () -> engine.route("claude-sonnet-4-6", GatewayEndpointType.MESSAGES));
    }

    @Test
    void messagesEndpointRejectsResponsesOnlyModels() {
        var responsesOnly = model("gpt-6.1-sol", false, 100);
        responsesOnly.endpointTypes = List.of("responses");
        var engine = engine(List.of(responsesOnly));

        assertThrows(BadRequestException.class, () -> engine.route("gpt-6.1-sol", GatewayEndpointType.MESSAGES));
    }

    @Test
    void fallbackModelsPreserveConfiguredOrderAndDropDuplicates() {
        var primary = model("deepseek", false, 100);
        primary.fallbackModelIds = List.of("gpt-6", "deepseek", "gemini", "gpt-6", "missing");
        var engine = engine(List.of(primary, model("gpt-6", false, 200), model("gemini", false, 300)));

        assertEquals(List.of("gpt-6", "gemini"),
                engine.fallbackModels("deepseek").stream().map(model -> model.modelId).toList());
    }

    @Test
    void fallbackModelsReturnEmptyWhenNotConfigured() {
        var engine = engine(List.of(model("deepseek", false, 100)));

        assertTrue(engine.fallbackModels("deepseek").isEmpty());
        assertTrue(engine.fallbackModels("unknown").isEmpty());
        assertTrue(engine.fallbackModels(null).isEmpty());
    }

    @Test
    void fallbackModelsKeepDisabledModelsForCallerToSkip() {
        var primary = model("deepseek", false, 100);
        primary.fallbackModelIds = List.of("gpt-6");
        var disabled = model("gpt-6", false, 200);
        disabled.enabled = Boolean.FALSE;
        var engine = engine(List.of(primary, disabled));

        assertEquals(List.of("gpt-6"),
                engine.fallbackModels("deepseek").stream().map(model -> model.modelId).toList());
    }

    @Test
    void modelConfigAcceptsPrefixedProviderModelFormat() {
        var engine = engine(List.of(model("deepseek-v4-flash", false, 100)), "deepseek/");

        assertEquals("deepseek-v4-flash", engine.modelConfig("deepseek/deepseek-v4-flash").modelId);
        assertNull(engine.modelConfig("deepseek/other-model"));
        assertNull(engine.modelConfig("azure/deepseek-v4-flash"));
    }

    @SuppressWarnings("unchecked")
    @Test
    void availableModelsCarryTheConfiguredContextWindow() {
        var model = model("kie-gpt-6.2-sol", false, 100);
        model.contextWindow = 922_000L;
        var engine = engine(List.of(model, model("no-window", false, 200)));

        var available = engine.availableModels();
        var published = engine.models();

        assertEquals(922_000L, available.stream()
                .filter(view -> "kie-gpt-6.2-sol".equals(view.modelId)).findFirst().orElseThrow().contextWindow);
        assertNull(available.stream()
                .filter(view -> "no-window".equals(view.modelId)).findFirst().orElseThrow().contextWindow);
        assertEquals(922_000L, published.stream()
                .filter(view -> "kie-gpt-6.2-sol".equals(view.id())).findFirst().orElseThrow().contextWindow());
        assertNull(published.stream()
                .filter(view -> "no-window".equals(view.id())).findFirst().orElseThrow().contextWindow());
    }

    @Test
    void registeredRouteResolvesAliasToItsProviderAndUpstreamModel() {
        var alias = model("deepseek-flash-3p-promax", false, 100);
        alias.upstreamModel = "deepseek-flash";

        var route = engine(List.of(alias)).registeredRoute("deepseek-flash-3p-promax");

        assertEquals("provider-1", route.provider().id);
        assertEquals("provider-1", route.provider().name);
        assertEquals("deepseek-flash", route.upstreamModel());
    }

    @Test
    void registeredRouteResolvesProviderPrefixedAlias() {
        var alias = model("deepseek-flash-3p-promax", false, 100);
        alias.upstreamModel = "deepseek-flash";

        var route = engine(List.of(alias), "deepseek/").registeredRoute("deepseek/deepseek-flash-3p-promax");

        assertEquals("provider-1", route.provider().id);
        assertEquals("deepseek-flash", route.upstreamModel());
    }

    @Test
    void registeredRouteIsNullForUnknownDisabledOrBlankModel() {
        var disabled = model("disabled-alias", false, 100);
        disabled.enabled = Boolean.FALSE;
        var engine = engine(List.of(model("known", false, 100), disabled));

        assertNull(engine.registeredRoute("unknown"));
        assertNull(engine.registeredRoute("disabled-alias"));
        assertNull(engine.registeredRoute(" "));
        assertNull(engine.registeredRoute(null));
    }

    @Test
    void registeredRouteIsNullWhenAliasIsServedByMoreThanOneProvider() {
        var first = model("shared-alias", false, 100);
        var second = model("shared-alias", false, 200);
        second.id = "shared-alias-2";
        second.providerId = "provider-2";
        var other = provider(null);
        other.id = "provider-2";
        other.name = "provider-2";
        var engine = new GatewayRoutingEngine();
        engine.providerStore = GatewayStoreTestSupport.providerStore(List.of(provider(null), other));
        engine.modelStore = GatewayStoreTestSupport.modelStore(List.of(first, second));

        assertNull(engine.registeredRoute("shared-alias"));
    }

    @Test
    void planeCatalogsOnlyListModelsThePlaneCanRoute() {
        var engine = pooledEngine();

        assertEquals(List.of("official-chat"),
                engine.availableModels(GatewayTrafficPlane.AGENT).stream().map(view -> view.modelId).toList());
        // EXTERNAL reaches the coding pool, plus the official pool for models missing from it
        assertEquals(List.of("coding-chat", "official-chat"),
                engine.availableModels(GatewayTrafficPlane.EXTERNAL).stream().map(view -> view.modelId).toList());
        assertEquals(List.of("coding-chat", "official-chat"),
                engine.availableModels(null).stream().map(view -> view.modelId).toList());
    }

    @Test
    void planeCatalogsKeepEveryModelWhileThePolicyIsDisabled() {
        var engine = pooledEngine();
        var disabled = GatewayRoutingPolicyService.defaultPolicyConfig();
        disabled.enabled = Boolean.FALSE;
        engine.policyStore.save(disabled);
        engine.invalidate();

        assertEquals(List.of("coding-chat", "official-chat"),
                engine.availableModels(GatewayTrafficPlane.AGENT).stream().map(view -> view.modelId).toList());
    }

    @Test
    void uniqueRouteForPlaneResolvesASingleProviderRoute() {
        var engine = pooledEngine();

        var resolution = engine.uniqueRouteForPlane("coding-chat", GatewayTrafficPlane.EXTERNAL);

        assertTrue(resolution.routable());
        assertEquals("coding-1", resolution.route().provider().id);
        assertEquals("coding-chat", resolution.route().upstreamModel());
    }

    @Test
    void uniqueRouteForPlaneIsAmbiguousWhenThePlaneCanOverflow() {
        // coding-chat also exists in the official pool, so EXTERNAL can serve it two ways
        var engine = pooledEngine(List.of(pooledModel("coding-chat", "coding-1", 100),
                pooledModel("coding-chat", "official-1", 200)));

        var resolution = engine.uniqueRouteForPlane("coding-chat", GatewayTrafficPlane.EXTERNAL);

        assertTrue(resolution.routable());
        assertNull(resolution.route());
    }

    @Test
    void uniqueRouteForPlaneIsAmbiguousWhenChatAndResponsesDisagree() {
        // absent from the coding pool, so both endpoints fall through to the official pool, where chat and
        // responses are served by different providers; a client-reported span does not name the endpoint
        var coding = provider(null);
        coding.id = "coding-1";
        coding.name = "neolink";
        coding.pool = GatewayRoutingConstants.POOL_CODING;
        coding.poolPriority = 10L;

        var officialChat = provider(null);
        officialChat.id = "official-1";
        officialChat.name = "official";
        officialChat.pool = GatewayRoutingConstants.POOL_OFFICIAL;
        officialChat.poolPriority = 100L;

        var officialResponses = provider(null);
        officialResponses.id = "official-2";
        officialResponses.name = "official-2";
        officialResponses.pool = GatewayRoutingConstants.POOL_OFFICIAL;
        officialResponses.poolPriority = 110L;

        var responsesModel = pooledModel("split-chat", "official-2", 300);
        responsesModel.endpointTypes = List.of("responses");

        var policy = GatewayRoutingPolicyService.defaultPolicyConfig();
        policy.enabled = Boolean.TRUE;

        var engine = new GatewayRoutingEngine();
        engine.providerStore = GatewayStoreTestSupport.providerStore(List.of(coding, officialChat, officialResponses));
        engine.modelStore = GatewayStoreTestSupport.modelStore(List.of(pooledModel("split-chat", "official-1", 200), responsesModel));
        engine.policyStore = GatewayStoreTestSupport.policyStore(policy);

        var resolution = engine.uniqueRouteForPlane("split-chat", GatewayTrafficPlane.EXTERNAL);

        assertTrue(resolution.routable());
        assertNull(resolution.route());
    }

    @Test
    void uniqueRouteForPlaneReportsModelsThePlaneCannotServe() {
        var engine = pooledEngine();

        var agent = engine.uniqueRouteForPlane("coding-chat", GatewayTrafficPlane.AGENT);
        assertFalse(agent.routable());
        assertNull(agent.route());

        var unknown = engine.uniqueRouteForPlane("never-registered", GatewayTrafficPlane.EXTERNAL);
        assertFalse(unknown.routable());
        assertNull(unknown.route());
    }

    @Test
    void isRoutableInPlaneFollowsThePlanePools() {
        var engine = pooledEngine();

        assertTrue(engine.isRoutableInPlane("official-chat", GatewayTrafficPlane.AGENT));
        assertFalse(engine.isRoutableInPlane("coding-chat", GatewayTrafficPlane.AGENT));
        assertTrue(engine.isRoutableInPlane("coding-chat", GatewayTrafficPlane.EXTERNAL));
        assertFalse(engine.isRoutableInPlane("never-registered", GatewayTrafficPlane.EXTERNAL));
    }

    private GatewayRoutingEngine pooledEngine() {
        return pooledEngine(List.of());
    }

    /** coding pool primary for EXTERNAL, official pool for AGENT, with the policy enabled. */
    private GatewayRoutingEngine pooledEngine(List<GatewayModelConfig> extraModels) {
        var coding = provider(null);
        coding.id = "coding-1";
        coding.name = "neolink";
        coding.pool = GatewayRoutingConstants.POOL_CODING;
        coding.poolPriority = 10L;

        var official = provider(null);
        official.id = "official-1";
        official.name = "official";
        official.pool = GatewayRoutingConstants.POOL_OFFICIAL;
        official.poolPriority = 100L;

        var models = new ArrayList<GatewayModelConfig>();
        models.add(pooledModel("coding-chat", coding.id, 100));
        models.add(pooledModel("official-chat", official.id, 200));
        models.addAll(extraModels);

        var policy = GatewayRoutingPolicyService.defaultPolicyConfig();
        policy.enabled = Boolean.TRUE;

        var engine = new GatewayRoutingEngine();
        engine.providerStore = GatewayStoreTestSupport.providerStore(List.of(coding, official));
        engine.modelStore = GatewayStoreTestSupport.modelStore(models);
        engine.policyStore = GatewayStoreTestSupport.policyStore(policy);
        return engine;
    }

    private GatewayModelConfig pooledModel(String modelId, String providerId, long priority) {
        var model = model(modelId, false, priority);
        model.id = modelId + "-" + providerId;
        model.providerId = providerId;
        return model;
    }

    private GatewayRoutingEngine engine(List<GatewayModelConfig> models) {
        return engine(models, null);
    }
    @SuppressWarnings("unchecked")
    private GatewayRoutingEngine engine(List<GatewayModelConfig> models, String modelPrefix) {
        var engine = new GatewayRoutingEngine();
        engine.providerStore = GatewayStoreTestSupport.providerStore(List.of(provider(modelPrefix)));
        engine.modelStore = GatewayStoreTestSupport.modelStore(models);
        return engine;
    }

    private GatewayProviderConfig provider(String modelPrefix) {
        var provider = new GatewayProviderConfig();
        provider.id = "provider-1";
        provider.name = "provider-1";
        provider.type = "litellm";
        provider.modelPrefix = modelPrefix;
        provider.enabled = Boolean.TRUE;
        return provider;
    }

    private GatewayModelConfig model(String modelId, boolean isDefault, long priority) {
        var model = new GatewayModelConfig();
        model.id = modelId;
        model.modelId = modelId;
        model.providerId = "provider-1";
        model.upstreamModel = modelId;
        model.endpointTypes = List.of("chat.completions");
        model.enabled = Boolean.TRUE;
        model.isDefault = isDefault;
        model.priority = priority;
        return model;
    }
}
