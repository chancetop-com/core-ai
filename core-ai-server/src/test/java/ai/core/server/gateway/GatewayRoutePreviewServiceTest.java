package ai.core.server.gateway;

import ai.core.api.server.gateway.GatewayRoutePreviewRequest;
import ai.core.api.server.gateway.GatewayRoutingConstants;
import ai.core.server.domain.GatewayModelConfig;
import ai.core.server.domain.GatewayPlaneRule;
import ai.core.server.domain.GatewayProviderConfig;
import ai.core.server.domain.GatewayRoutingPolicyConfig;
import ai.core.server.domain.User;
import ai.core.server.user.UserStore;
import core.framework.web.exception.BadRequestException;
import core.framework.web.exception.ForbiddenException;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Route preview: the chain an operator sees for a plane/model/endpoint, without any upstream call.
 *
 * @author stephen
 */
class GatewayRoutePreviewServiceTest {
    private static GatewayRoutePreviewRequest request(String plane, String model, String endpoint, Boolean overflowAllowed) {
        var request = new GatewayRoutePreviewRequest();
        request.plane = plane;
        request.model = model;
        request.endpoint = endpoint;
        request.overflowAllowed = overflowAllowed;
        return request;
    }

    private final UserStore userStore = mock(UserStore.class);
    private final GatewayRoutePreviewService service = new GatewayRoutePreviewService();

    GatewayRoutePreviewServiceTest() {
        service.userStore = userStore;
        service.failover = new GatewayModelFailover();
        service.overflowCircuitBreaker = new GatewayOverflowCircuitBreaker();
        service.routingEngine = engine(List.of(
                bindingsProvider("cod-1", "neolink", GatewayRoutingConstants.POOL_CODING, 10L,
                        Map.of("claude-sonnet", "neolink-sonnet")),
                explicitProvider("off-1", "official-a", GatewayRoutingConstants.POOL_OFFICIAL, 50L, null)),
                List.of(model("claude-sonnet", "off-1", "claude-sonnet-official", 100L)),
                enabledPolicy());
    }

    private void stubAdmin() {
        var user = new User();
        user.id = "admin-1";
        user.role = "admin";
        when(userStore.get("admin-1")).thenReturn(Optional.of(user));
    }

    @Test
    void previewsPrimaryChainThenOverflowInOrder() {
        stubAdmin();

        var view = service.preview(request("external", "claude-sonnet", "chat.completions", null), "admin-1");

        assertEquals("external", view.plane);
        assertEquals("claude-sonnet", view.model);
        assertEquals("chat.completions", view.endpoint);
        assertTrue(view.policyActive);
        assertEquals(List.of(GatewayRoutingConstants.POOL_CODING), view.primaryPools);
        assertFalse(view.overflowSuppressed);
        assertEquals(List.of(1, 2), view.attempts.stream().map(attempt -> attempt.order).toList());
        assertEquals("cod-1", view.attempts.get(0).providerId);
        assertEquals("neolink-sonnet", view.attempts.get(0).upstreamModel);
        assertEquals("PRIMARY_POOL", view.attempts.get(0).stage);
        assertFalse(view.attempts.get(0).crossPoolOverflow);
        assertEquals("off-1", view.attempts.get(1).providerId);
        assertEquals(GatewayRoutingConstants.POOL_OFFICIAL, view.attempts.get(1).pool);
        assertEquals("CROSS_POOL_OVERFLOW", view.attempts.get(1).stage);
        assertTrue(view.attempts.get(1).crossPoolOverflow);
    }

    @Test
    void agentPlaneNeverPreviewsOverflow() {
        stubAdmin();

        var view = service.preview(request("agent", "claude-sonnet", "chat.completions", null), "admin-1");

        assertEquals("agent", view.plane);
        assertEquals(1, view.attempts.size());
        assertEquals("off-1", view.attempts.get(0).providerId);
        assertFalse(view.attempts.get(0).crossPoolOverflow);
    }

    @Test
    void explicitOverflowSuppressionPreviewsTheKillSwitchState() {
        stubAdmin();

        var view = service.preview(request("external", "claude-sonnet", "chat.completions", Boolean.FALSE), "admin-1");

        assertTrue(view.overflowSuppressed);
        assertEquals(1, view.attempts.size());
        assertEquals("cod-1", view.attempts.get(0).providerId);
    }

    @Test
    void endpointDefaultsToChatAndRejectsUnsupportedValues() {
        stubAdmin();

        assertEquals("chat.completions", service.preview(request("external", "claude-sonnet", null, null), "admin-1").endpoint);

        var image = assertThrows(BadRequestException.class,
                () -> service.preview(request("external", "claude-sonnet", "image.generations", null), "admin-1"));
        assertTrue(image.getMessage().contains("route preview only covers"), image.getMessage());

        assertThrows(BadRequestException.class,
                () -> service.preview(request("external", "claude-sonnet", "nonsense", null), "admin-1"));
    }

    @Test
    void modelAndPlaneAreRequired() {
        stubAdmin();

        assertThrows(BadRequestException.class, () -> service.preview(request("external", " ", "chat.completions", null), "admin-1"));
        assertThrows(BadRequestException.class, () -> service.preview(request(null, "claude-sonnet", "chat.completions", null), "admin-1"));
        assertThrows(BadRequestException.class, () -> service.preview(null, "admin-1"));
    }

    @Test
    void previewRequiresAnAdministrator() {
        var user = new User();
        user.id = "user-1";
        user.role = "user";
        when(userStore.get("user-1")).thenReturn(Optional.of(user));

        assertThrows(ForbiddenException.class,
                () -> service.preview(request("external", "claude-sonnet", "chat.completions", null), "user-1"));
    }

    private GatewayRoutingEngine engine(List<GatewayProviderConfig> providers, List<GatewayModelConfig> models,
                                        GatewayRoutingPolicyConfig policy) {
        var engine = new GatewayRoutingEngine();
        engine.providerStore = GatewayStoreTestSupport.providerStore(providers);
        engine.modelStore = GatewayStoreTestSupport.modelStore(models);
        engine.policyStore = GatewayStoreTestSupport.policyStore(policy);
        return engine;
    }

    private GatewayRoutingPolicyConfig enabledPolicy() {
        var policy = GatewayRoutingPolicyService.defaultPolicyConfig();
        policy.enabled = Boolean.TRUE;
        var external = new GatewayPlaneRule();
        external.plane = GatewayRoutingConstants.PLANE_EXTERNAL;
        external.primaryPools = List.of(GatewayRoutingConstants.POOL_CODING);
        external.overflowEnabled = Boolean.TRUE;
        external.overflowPools = List.of(GatewayRoutingConstants.POOL_OFFICIAL);
        external.overflowTrigger = GatewayRoutingConstants.OVERFLOW_TRIGGER_QUOTA_ONLY;
        external.missingModelPolicy = GatewayRoutingConstants.MISSING_MODEL_ALLOW_OFFICIAL_DIRECT;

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
