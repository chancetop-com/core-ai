package ai.core.server.gateway;

import ai.core.api.server.gateway.GatewayRoutingConstants;
import ai.core.server.domain.GatewayModelConfig;
import ai.core.server.domain.GatewayPlaneRule;
import ai.core.server.domain.GatewayProviderConfig;
import ai.core.server.domain.GatewayRoutingPolicyConfig;
import core.framework.web.exception.BadRequestException;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Unit tests for {@link GatewayAttemptPlanner} and {@link GatewayTrafficPlane}.
 *
 * @author stephen
 */
class GatewayAttemptPlannerTest {
    @Test
    void trafficPlaneParseSupportsCanonicalValuesAndRejectsInvalid() {
        assertEquals(GatewayTrafficPlane.EXTERNAL, GatewayTrafficPlane.parse("external"));
        assertEquals(GatewayTrafficPlane.EXTERNAL, GatewayTrafficPlane.parse(" EXTERNAL "));
        assertEquals(GatewayTrafficPlane.AGENT, GatewayTrafficPlane.parse("agent"));
        assertThrows(BadRequestException.class, () -> GatewayTrafficPlane.parse(null));
        assertThrows(BadRequestException.class, () -> GatewayTrafficPlane.parse(" "));
        assertThrows(BadRequestException.class, () -> GatewayTrafficPlane.parse("staging"));
    }

    @Test
    void policyDisabledProducesSingleLegacyCandidateMatchingLegacyRouteSemantics() {
        var provider = explicitProvider("p-1", "deepseek", "official", 100L, "deepseek/");
        var chat = model("deepseek-v4", provider.id, "deepseek-v4", 100L);
        var fallback = model("fallback-msg", provider.id, "fallback-msg", 200L);
        fallback.messagesFallback = Boolean.TRUE;
        var disabled = model("disabled-m", provider.id, "disabled-m", 50L);
        disabled.enabled = Boolean.FALSE;

        var policy = GatewayRoutingPolicyService.defaultPolicyConfig();
        policy.enabled = Boolean.FALSE;
        var engine = engine(List.of(provider), List.of(chat, fallback, disabled), policy);

        var prefixedPlan = engine.planAttempts("deepseek/deepseek-v4", GatewayEndpointType.CHAT_COMPLETIONS, GatewayTrafficPlane.EXTERNAL);
        assertFalse(prefixedPlan.policyActive());
        assertEquals(1, prefixedPlan.orderedAttempts().size());
        assertEquals(AttemptStage.LEGACY, prefixedPlan.orderedAttempts().getFirst().stage());
        assertEquals("deepseek-v4", prefixedPlan.orderedAttempts().getFirst().upstreamModel());
        assertTrue(prefixedPlan.overflowAttempts().isEmpty());

        var msgFallbackPlan = engine.planAttempts("claude-sonnet-4-6", GatewayEndpointType.MESSAGES, GatewayTrafficPlane.EXTERNAL);
        assertFalse(msgFallbackPlan.policyActive());
        assertEquals("fallback-msg", msgFallbackPlan.orderedAttempts().getFirst().upstreamModel());

        var disabledError = assertThrows(BadRequestException.class,
                () -> engine.planAttempts("disabled-m", GatewayEndpointType.CHAT_COMPLETIONS, GatewayTrafficPlane.EXTERNAL));
        assertTrue(disabledError.getMessage().contains("disabled"));
    }

    @Test
    void agentPlaneOnlyMatchesOfficialPoolAndNeverOverflowsEvenIfRuleSetsOverflow() {
        var official = explicitProvider("official-1", "official-openai", "official", 100L, null);
        var coding = bindingsProvider("coding-1", "neolink", "coding", 10L, Map.of("gpt-5", "neolink-gpt-5"));
        var officialModel = model("gpt-5", official.id, "gpt-5-official", 100L);

        var policy = enabledPolicy(GatewayRoutingConstants.MISSING_MODEL_ALLOW_OFFICIAL_DIRECT, true);
        var agentRule = policy.planes.stream().filter(rule -> "agent".equals(rule.plane)).findFirst().orElseThrow();
        agentRule.overflowEnabled = Boolean.TRUE;
        agentRule.overflowPools = List.of("coding");

        var engine = engine(List.of(official, coding), List.of(officialModel), policy);

        var plan = engine.planAttempts("gpt-5", GatewayEndpointType.CHAT_COMPLETIONS, GatewayTrafficPlane.AGENT);

        assertTrue(plan.policyActive());
        assertEquals(GatewayTrafficPlane.AGENT, plan.plane());
        assertEquals(1, plan.attempts().size());
        assertEquals("official-1", plan.attempts().getFirst().provider().id);
        assertEquals("gpt-5-official", plan.attempts().getFirst().upstreamModel());
        assertTrue(plan.overflowAttempts().isEmpty());
        assertEquals(1, plan.orderedAttempts().size());
    }

    @Test
    void externalPlaneOrdersCodingByPoolPriorityThenModelPriorityAndAppendsOfficialOverflow() {
        var codingSlow = bindingsProvider("coding-2", "neolink-b", "coding", 200L, Map.of("claude-sonnet", "neolink-b-sonnet"));
        var codingFast = bindingsProvider("coding-1", "neolink-a", "coding", 50L, Map.of("claude-sonnet", "neolink-a-sonnet"));
        var officialBackup = explicitProvider("off-2", "official-b", "official", 200L, null);
        var officialPrimary = explicitProvider("off-1", "official-a", "official", 50L, null);
        var m1 = model("claude-sonnet", officialPrimary.id, "claude-sonnet-official-a", 100L);
        var m2 = model("claude-sonnet", officialBackup.id, "claude-sonnet-official-b", 50L);
        m2.id = "claude-sonnet-2";

        var policy = enabledPolicy(GatewayRoutingConstants.MISSING_MODEL_ALLOW_OFFICIAL_DIRECT, true);
        var engine = engine(List.of(codingSlow, codingFast, officialBackup, officialPrimary), List.of(m1, m2), policy);

        var plan = engine.planAttempts("claude-sonnet", GatewayEndpointType.CHAT_COMPLETIONS, GatewayTrafficPlane.EXTERNAL);

        assertTrue(plan.policyActive());
        assertEquals(List.of("coding-1", "coding-2"), plan.attempts().stream().map(a -> a.provider().id).toList());
        assertEquals(List.of("off-1", "off-2"), plan.overflowAttempts().stream().map(a -> a.provider().id).toList());
        assertTrue(plan.overflowAttempts().stream().allMatch(PlannedAttempt::crossPoolOverflow));
        assertTrue(plan.overflowAttempts().stream().allMatch(a -> a.stage() == AttemptStage.CROSS_POOL_OVERFLOW));
        assertEquals(List.of("coding-1", "coding-2", "off-1", "off-2"),
                plan.orderedAttempts().stream().map(a -> a.provider().id).toList());
    }

    @Test
    void externalStrictRejectsModelMissingFromCodingPool() {
        var official = explicitProvider("off-1", "official", "official", 100L, null);
        var coding = bindingsProvider("cod-1", "neolink", "coding", 100L, Map.of("gpt-5", "neolink-gpt-5"));
        var officialOnly = model("o3-pro", official.id, "o3-pro", 100L);
        var shared = model("gpt-5", official.id, "gpt-5", 100L);

        var policy = enabledPolicy(GatewayRoutingConstants.MISSING_MODEL_STRICT, true);
        var engine = engine(List.of(official, coding), List.of(shared, officialOnly), policy);

        var error = assertThrows(BadRequestException.class,
                () -> engine.planAttempts("o3-pro", GatewayEndpointType.CHAT_COMPLETIONS, GatewayTrafficPlane.EXTERNAL));
        assertTrue(error.getMessage().contains("o3-pro"));
        assertTrue(error.getMessage().contains("external"));
        assertTrue(error.getMessage().contains("coding"));
    }

    @Test
    void externalAllowOfficialDirectRoutesDirectlyToOfficialWithoutTouchingCoding() {
        var official = explicitProvider("off-1", "official", "official", 100L, null);
        var coding = bindingsProvider("cod-1", "neolink", "coding", 100L, Map.of("gpt-5", "neolink-gpt-5"));
        var officialOnly = model("o3-pro", official.id, "o3-pro-upstream", 100L);
        var shared = model("gpt-5", official.id, "gpt-5", 100L);

        var policy = enabledPolicy(GatewayRoutingConstants.MISSING_MODEL_ALLOW_OFFICIAL_DIRECT, true);
        var engine = engine(List.of(official, coding), List.of(shared, officialOnly), policy);

        var plan = engine.planAttempts("o3-pro", GatewayEndpointType.CHAT_COMPLETIONS, GatewayTrafficPlane.EXTERNAL);

        assertTrue(plan.policyActive());
        assertTrue(plan.attempts().isEmpty());
        assertEquals(1, plan.overflowAttempts().size());
        assertEquals("off-1", plan.overflowAttempts().getFirst().provider().id);
        assertEquals("o3-pro-upstream", plan.overflowAttempts().getFirst().upstreamModel());
        assertEquals(AttemptStage.MISSING_MODEL_DIRECT, plan.overflowAttempts().getFirst().stage());
        assertTrue(plan.overflowAttempts().getFirst().crossPoolOverflow());
        assertEquals(GatewayAttemptPlanner.OVERFLOW_REASON_MISSING_MODEL_DIRECT, plan.overflowReason());
        assertEquals(1, plan.orderedAttempts().size());

        // When overflowAllowed=false (circuit breaker open boundary), allow-official-direct degrades to strict 400
        assertThrows(BadRequestException.class, () -> engine.planAttempts(
                "o3-pro", GatewayEndpointType.CHAT_COMPLETIONS, GatewayTrafficPlane.EXTERNAL, null, false));
    }

    @Test
    void bindingsReuseOfficialCanonicalMetadataAndSkipWhenOfficialRowMissingOrDisabled() {
        var official = explicitProvider("off-1", "official", "official", 100L, null);
        var coding = bindingsProvider("cod-1", "neolink", "coding", 100L, Map.of(
                "claude-sonnet", "neolink/claude-sonnet",
                "disabled-model", "neolink/disabled",
                "orphan-model", "neolink/orphan"));

        var canonical = model("claude-sonnet", official.id, "claude-sonnet-official", 100L);
        canonical.contextWindow = 200_000L;
        canonical.supportsVision = Boolean.TRUE;
        canonical.reasoningEfforts = List.of("low", "high");
        canonical.temperature = 0.5;

        var disabledOfficial = model("disabled-model", official.id, "disabled-upstream", 100L);
        disabledOfficial.enabled = Boolean.FALSE;

        var policy = enabledPolicy(GatewayRoutingConstants.MISSING_MODEL_STRICT, true);
        var engine = engine(List.of(official, coding), List.of(canonical, disabledOfficial), policy);

        var plan = engine.planAttempts("claude-sonnet", GatewayEndpointType.CHAT_COMPLETIONS, GatewayTrafficPlane.EXTERNAL);
        var primary = plan.attempts().getFirst();
        assertEquals("cod-1", primary.provider().id);
        assertEquals("claude-sonnet", primary.modelId());
        assertEquals("neolink/claude-sonnet", primary.upstreamModel());
        assertEquals(200_000L, primary.modelConfig().contextWindow);
        assertEquals(Boolean.TRUE, primary.modelConfig().supportsVision);
        assertEquals(List.of("low", "high"), primary.modelConfig().reasoningEfforts);
        assertEquals(0.5, primary.modelConfig().temperature);

        var disabledError = assertThrows(BadRequestException.class,
                () -> engine.planAttempts("disabled-model", GatewayEndpointType.CHAT_COMPLETIONS, GatewayTrafficPlane.EXTERNAL));
        assertTrue(disabledError.getMessage().contains("disabled"));

        assertThrows(BadRequestException.class,
                () -> engine.planAttempts("orphan-model", GatewayEndpointType.CHAT_COMPLETIONS, GatewayTrafficPlane.EXTERNAL));
    }

    @Test
    void prefixMatchingDoesNotCrossPools() {
        var officialAzure = explicitProvider("off-azure", "azure-official", "official", 100L, "azure/");
        var coding = bindingsProvider("cod-1", "neolink", "coding", 100L, Map.of("gpt-5.2", "neolink-gpt-5.2"));
        var officialModel = model("gpt-5.2", officialAzure.id, "gpt-5.2-azure", 100L);

        var policy = enabledPolicy(GatewayRoutingConstants.MISSING_MODEL_ALLOW_OFFICIAL_DIRECT, true);
        var engine = engine(List.of(officialAzure, coding), List.of(officialModel), policy);

        // Even under allow-official-direct, external request with official prefix must not bypass coding pool
        assertThrows(BadRequestException.class,
                () -> engine.planAttempts("azure/gpt-5.2", GatewayEndpointType.CHAT_COMPLETIONS, GatewayTrafficPlane.EXTERNAL));

        // Agent plane can match the official prefix within its own official primary pool
        var agentPlan = engine.planAttempts("azure/gpt-5.2", GatewayEndpointType.CHAT_COMPLETIONS, GatewayTrafficPlane.AGENT);
        assertEquals("off-azure", agentPlan.attempts().getFirst().provider().id);
        assertEquals("gpt-5.2", agentPlan.attempts().getFirst().modelId());
    }

    @Test
    void messagesFallbackResolvesOnlyInsidePrimaryPool() {
        var official = explicitProvider("off-1", "official", "official", 100L, null);
        var coding = bindingsProvider("cod-1", "neolink", "coding", 100L, Map.of("coding-claude", "neolink-claude"));
        var officialOnlyFallback = model("official-fallback", official.id, "official-fallback", 100L);
        officialOnlyFallback.messagesFallback = Boolean.TRUE;
        var codingClaude = model("coding-claude", official.id, "coding-claude-official", 200L);

        var policy = enabledPolicy(GatewayRoutingConstants.MISSING_MODEL_STRICT, true);
        var externalRule = policy.planes.stream().filter(rule -> "external".equals(rule.plane)).findFirst().orElseThrow();
        externalRule.messagesFallbackModelId = "coding-claude";

        var engine = engine(List.of(official, coding), List.of(officialOnlyFallback, codingClaude), policy);
        var plan = engine.planAttempts("unknown-claude-name", GatewayEndpointType.MESSAGES, GatewayTrafficPlane.EXTERNAL);
        assertEquals("cod-1", plan.attempts().getFirst().provider().id);
        assertEquals("coding-claude", plan.attempts().getFirst().modelId());
        assertEquals("neolink-claude", plan.attempts().getFirst().upstreamModel());

        // Without rule.messagesFallbackModelId, global messagesFallback in official pool must NOT be used across pools
        externalRule.messagesFallbackModelId = null;
        engine.invalidate();
        assertThrows(BadRequestException.class,
                () -> engine.planAttempts("unknown-claude-name", GatewayEndpointType.MESSAGES, GatewayTrafficPlane.EXTERNAL));
    }

    @Test
    void emptyModelUsesRuleDefaultChatModelIdWithinPrimaryPool() {
        var official = explicitProvider("off-1", "official", "official", 100L, null);
        var coding = bindingsProvider("cod-1", "neolink", "coding", 100L, Map.of(
                "model-a", "neolink-a",
                "model-b", "neolink-b"));
        var modelA = model("model-a", official.id, "model-a", 10L);
        modelA.isDefault = Boolean.TRUE;
        var modelB = model("model-b", official.id, "model-b", 200L);

        var policy = enabledPolicy(GatewayRoutingConstants.MISSING_MODEL_STRICT, true);
        var externalRule = policy.planes.stream().filter(rule -> "external".equals(rule.plane)).findFirst().orElseThrow();
        externalRule.defaultChatModelId = "model-b";

        var engine = engine(List.of(official, coding), List.of(modelA, modelB), policy);

        var plan = engine.planAttempts(" ", GatewayEndpointType.CHAT_COMPLETIONS, GatewayTrafficPlane.EXTERNAL);
        assertEquals("model-b", plan.attempts().getFirst().modelId());
        assertEquals("neolink-b", plan.attempts().getFirst().upstreamModel());

        var emptyCodingPolicy = enabledPolicy(GatewayRoutingConstants.MISSING_MODEL_STRICT, false);
        var noCodingEngine = engine(List.of(official), List.of(modelA), emptyCodingPolicy);
        var error = assertThrows(BadRequestException.class,
                () -> noCodingEngine.planAttempts(null, GatewayEndpointType.CHAT_COMPLETIONS, GatewayTrafficPlane.EXTERNAL));
        assertTrue(error.getMessage().contains("model is required"));
    }

    @Test
    void quotaCooldownSkipsPrimaryPoolWhileOutageCooldownKeepsItUnderQuotaOnlyTrigger() {
        var official = explicitProvider("off-1", "official", "official", 100L, null);
        var coding = bindingsProvider("cod-1", "neolink", "coding", 100L, Map.of("claude-sonnet", "neolink-sonnet"));
        var canonical = model("claude-sonnet", official.id, "claude-sonnet-official", 100L);

        var policy = enabledPolicy(GatewayRoutingConstants.MISSING_MODEL_ALLOW_OFFICIAL_DIRECT, true);
        var externalRule = policy.planes.stream().filter(rule -> "external".equals(rule.plane)).findFirst().orElseThrow();
        var engine = engine(List.of(official, coding), List.of(canonical), policy);

        var quotaCooledDown = engine.planAttempts("claude-sonnet", GatewayEndpointType.CHAT_COMPLETIONS, GatewayTrafficPlane.EXTERNAL,
                (providerId, modelId) -> "cod-1".equals(providerId) && "claude-sonnet".equals(modelId),
                (providerId, modelId) -> "cod-1".equals(providerId) && "claude-sonnet".equals(modelId),
                true);
        assertEquals(List.of("off-1", "cod-1"), quotaCooledDown.orderedAttempts().stream().map(a -> a.provider().id).toList());
        assertTrue(quotaCooledDown.orderedAttempts().getFirst().crossPoolOverflow());
        assertFalse(quotaCooledDown.orderedAttempts().getLast().crossPoolOverflow());
        assertNull(quotaCooledDown.overflowReason());

        var outageCooledDown = engine.planAttempts("claude-sonnet", GatewayEndpointType.CHAT_COMPLETIONS, GatewayTrafficPlane.EXTERNAL,
                (providerId, modelId) -> "cod-1".equals(providerId) && "claude-sonnet".equals(modelId),
                null,
                true);
        assertEquals(List.of("cod-1", "off-1"), outageCooledDown.orderedAttempts().stream().map(a -> a.provider().id).toList());

        externalRule.overflowTrigger = GatewayRoutingConstants.OVERFLOW_TRIGGER_QUOTA_AND_OUTAGE;
        engine.invalidate();
        var outageOverflow = engine.planAttempts("claude-sonnet", GatewayEndpointType.CHAT_COMPLETIONS, GatewayTrafficPlane.EXTERNAL,
                (providerId, modelId) -> "cod-1".equals(providerId) && "claude-sonnet".equals(modelId),
                null,
                true);
        assertEquals(List.of("off-1", "cod-1"), outageOverflow.orderedAttempts().stream().map(a -> a.provider().id).toList());
    }

    @Test
    void distinguishesUnsupportedEndpointFromMissingModelAndKeepsFallbacksInPool() {
        var official = explicitProvider("off-1", "official", "official", 100L, null);
        var coding = bindingsProvider("cod-1", "neolink", "coding", 100L, Map.of("resp-only", "neolink-resp", "primary-chat", "neolink-primary"));
        var respOnly = model("resp-only", official.id, "resp-only", 100L);
        respOnly.endpointTypes = List.of("responses");
        var primaryChat = model("primary-chat", official.id, "primary-chat", 100L);
        primaryChat.fallbackModelIds = List.of("official-only-fb");
        var officialOnlyFb = model("official-only-fb", official.id, "official-only-fb", 200L);

        var policy = enabledPolicy(GatewayRoutingConstants.MISSING_MODEL_ALLOW_OFFICIAL_DIRECT, true);
        var engine = engine(List.of(official, coding), List.of(respOnly, primaryChat, officialOnlyFb), policy);

        var unsupported = assertThrows(BadRequestException.class,
                () -> engine.planAttempts("resp-only", GatewayEndpointType.CHAT_COMPLETIONS, GatewayTrafficPlane.EXTERNAL));
        assertTrue(unsupported.getMessage().contains("does not support endpoint"));
        assertTrue(unsupported.getMessage().contains("external"));

        var plan = engine.planAttempts("primary-chat", GatewayEndpointType.CHAT_COMPLETIONS, GatewayTrafficPlane.EXTERNAL);
        assertEquals(List.of("primary-chat"), plan.attempts().stream().map(PlannedAttempt::modelId).toList());
        assertEquals(List.of("primary-chat"), plan.overflowAttempts().stream().map(PlannedAttempt::modelId).toList());
    }

    private GatewayRoutingEngine engine(List<GatewayProviderConfig> providers, List<GatewayModelConfig> models,
                                        GatewayRoutingPolicyConfig policy) {
        var engine = new GatewayRoutingEngine();
        engine.providerStore = GatewayStoreTestSupport.providerStore(providers);
        engine.modelStore = GatewayStoreTestSupport.modelStore(models);
        engine.policyStore = GatewayStoreTestSupport.policyStore(policy);
        return engine;
    }

    private GatewayRoutingPolicyConfig enabledPolicy(String missingModelPolicy, boolean overflowEnabled) {
        var policy = GatewayRoutingPolicyService.defaultPolicyConfig();
        policy.enabled = Boolean.TRUE;
        var external = new GatewayPlaneRule();
        external.plane = GatewayRoutingConstants.PLANE_EXTERNAL;
        external.primaryPools = List.of(GatewayRoutingConstants.POOL_CODING);
        external.overflowEnabled = overflowEnabled;
        external.overflowPools = List.of(GatewayRoutingConstants.POOL_OFFICIAL);
        external.overflowTrigger = GatewayRoutingConstants.OVERFLOW_TRIGGER_QUOTA_ONLY;
        external.missingModelPolicy = missingModelPolicy;

        var agent = new GatewayPlaneRule();
        agent.plane = GatewayRoutingConstants.PLANE_AGENT;
        agent.primaryPools = List.of(GatewayRoutingConstants.POOL_OFFICIAL);
        agent.overflowEnabled = Boolean.FALSE;
        agent.overflowPools = List.of();
        agent.overflowTrigger = GatewayRoutingConstants.OVERFLOW_TRIGGER_QUOTA_ONLY;
        agent.missingModelPolicy = GatewayRoutingConstants.MISSING_MODEL_STRICT;

        policy.planes = List.of(external, agent);
        return policy;
    }

    private GatewayProviderConfig explicitProvider(String id, String name, String pool, long poolPriority, String prefix) {
        var provider = new GatewayProviderConfig();
        provider.id = id;
        provider.name = name;
        provider.type = "litellm";
        provider.enabled = Boolean.TRUE;
        provider.pool = pool;
        provider.poolPriority = poolPriority;
        provider.modelPrefix = prefix;
        provider.modelManagementMode = GatewayRoutingConstants.MODEL_MANAGEMENT_EXPLICIT_ROWS;
        return provider;
    }

    private GatewayProviderConfig bindingsProvider(String id, String name, String pool, long poolPriority, Map<String, String> bindings) {
        var provider = new GatewayProviderConfig();
        provider.id = id;
        provider.name = name;
        provider.type = "litellm";
        provider.enabled = Boolean.TRUE;
        provider.pool = pool;
        provider.poolPriority = poolPriority;
        provider.modelManagementMode = GatewayRoutingConstants.MODEL_MANAGEMENT_BINDINGS;
        provider.modelBindings = bindings;
        return provider;
    }

    private GatewayModelConfig model(String modelId, String providerId, String upstreamModel, long priority) {
        var model = new GatewayModelConfig();
        model.id = modelId;
        model.modelId = modelId;
        model.providerId = providerId;
        model.upstreamModel = upstreamModel;
        model.endpointTypes = List.of("chat.completions");
        model.enabled = Boolean.TRUE;
        model.priority = priority;
        return model;
    }
}
