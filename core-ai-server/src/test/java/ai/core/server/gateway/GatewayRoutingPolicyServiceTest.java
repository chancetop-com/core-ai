package ai.core.server.gateway;

import ai.core.api.server.gateway.GatewayOverflowCircuitBreakerView;
import ai.core.api.server.gateway.GatewayPlaneRuleView;
import ai.core.api.server.gateway.GatewayRoutingConstants;
import ai.core.api.server.gateway.GatewayRoutingPolicyRequest;
import ai.core.server.domain.GatewayOverflowCircuitBreakerConfig;
import ai.core.server.domain.GatewayPlaneRule;
import ai.core.server.domain.GatewayProviderConfig;
import ai.core.server.domain.GatewayRoutingPolicyConfig;
import ai.core.server.domain.User;
import ai.core.server.user.UserStore;
import core.framework.web.exception.BadRequestException;
import core.framework.web.exception.ForbiddenException;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Unit tests for {@link GatewayRoutingPolicyService}.
 *
 * @author stephen
 */
class GatewayRoutingPolicyServiceTest {
    private GatewayRoutingPolicyStore policyStore;
    private GatewayProviderStore providerStore;
    private GatewayRoutingEngine routingEngine;

    @Test
    void getReturnsDisabledDefaultPolicyWhenAbsent() {
        var service = serviceWithUser(admin("admin-1"));
        when(policyStore.get()).thenReturn(Optional.empty());

        var view = service.get("admin-1");

        assertEquals(Boolean.FALSE, view.enabled);
        assertEquals(GatewayRoutingConstants.DEFAULT_SCOPED_ENDPOINTS, view.scopedEndpoints);
        assertEquals(2, view.planes.size());
        assertEquals(GatewayRoutingConstants.PLANE_EXTERNAL, view.planes.get(0).plane);
        assertEquals(GatewayRoutingConstants.MISSING_MODEL_ALLOW_OFFICIAL_DIRECT, view.planes.get(0).missingModelPolicy);
        assertEquals(GatewayRoutingConstants.PLANE_AGENT, view.planes.get(1).plane);
        assertEquals(Boolean.FALSE, view.planes.get(1).overflowEnabled);
        assertFalse(view.quotaErrorKeywords.isEmpty());
        assertEquals(3, view.overflowCircuitBreaker.consecutiveQuotaFailures);
        assertEquals(2, view.overflowCircuitBreaker.openMinutes);
    }

    @Test
    void rejectsNonAdminAccess() {
        var service = serviceWithUser(user("user-1"));

        assertThrows(ForbiddenException.class, () -> service.get("user-1"));
        assertThrows(ForbiddenException.class, () -> service.save(new GatewayRoutingPolicyRequest(), "user-1"));
    }

    @Test
    void rejectsUnsupportedPlaneName() {
        var service = serviceWithUser(admin("admin-1"));
        var policy = validPolicy(false);
        policy.planes = List.of(externalRule(), planeRule("staging", List.of("coding"), false, List.of()));

        assertThrows(BadRequestException.class, () -> service.save(policy));
    }

    @Test
    void rejectsMissingRequiredPlaneRule() {
        var service = serviceWithUser(admin("admin-1"));
        var policy = validPolicy(false);
        policy.planes = List.of(externalRule());

        var error = assertThrows(BadRequestException.class, () -> service.save(policy));
        assertTrue(error.getMessage().contains("agent"));
    }

    @Test
    void rejectsAgentPlaneCrossPoolOverflow() {
        var service = serviceWithUser(admin("admin-1"));

        var enabledOverflow = validPolicy(false);
        var agentWithOverflow = agentRule();
        agentWithOverflow.overflowEnabled = Boolean.TRUE;
        enabledOverflow.planes = List.of(externalRule(), agentWithOverflow);
        var error1 = assertThrows(BadRequestException.class, () -> service.save(enabledOverflow));
        assertTrue(error1.getMessage().contains("agent plane is fixed to the official pool"));

        var poolsOnly = validPolicy(false);
        var agentWithPools = agentRule();
        agentWithPools.overflowPools = List.of("coding");
        poolsOnly.planes = List.of(externalRule(), agentWithPools);
        var error2 = assertThrows(BadRequestException.class, () -> service.save(poolsOnly));
        assertTrue(error2.getMessage().contains("agent plane is fixed to the official pool"));
    }

    @Test
    void rejectsExternalOverflowEnabledWithEmptyOverflowPools() {
        var service = serviceWithUser(admin("admin-1"));
        var policy = validPolicy(false);
        var external = externalRule();
        external.overflowEnabled = Boolean.TRUE;
        external.overflowPools = List.of();
        policy.planes = List.of(external, agentRule());

        assertThrows(BadRequestException.class, () -> service.save(policy));
    }

    @Test
    void validatesMissingModelPolicyWhitelistAndDefault() {
        var service = serviceWithUser(admin("admin-1"));
        var invalid = validPolicy(false);
        var badExternal = externalRule();
        badExternal.missingModelPolicy = "guess";
        invalid.planes = List.of(badExternal, agentRule());
        assertThrows(BadRequestException.class, () -> service.save(invalid));

        var defaulted = validPolicy(false);
        var blankExternal = externalRule();
        blankExternal.missingModelPolicy = " ";
        defaulted.planes = List.of(blankExternal, agentRule());
        var saved = service.save(defaulted);
        assertEquals(GatewayRoutingConstants.MISSING_MODEL_ALLOW_OFFICIAL_DIRECT, saved.planes.getFirst().missingModelPolicy);
    }

    @Test
    void validatesOverflowTriggerWhitelistAndDefault() {
        var service = serviceWithUser(admin("admin-1"));
        var invalid = validPolicy(false);
        var badExternal = externalRule();
        badExternal.overflowTrigger = "EVERYTHING";
        invalid.planes = List.of(badExternal, agentRule());
        assertThrows(BadRequestException.class, () -> service.save(invalid));

        var valid = validPolicy(false);
        var outageExternal = externalRule();
        outageExternal.overflowTrigger = "quota_and_outage";
        valid.planes = List.of(outageExternal, agentRule());
        var saved = service.save(valid);
        assertEquals(GatewayRoutingConstants.OVERFLOW_TRIGGER_QUOTA_AND_OUTAGE, saved.planes.getFirst().overflowTrigger);
    }

    @Test
    void rejectsEnablingPolicyWhenEnabledProvidersHaveNoPool() {
        var service = serviceWithUser(admin("admin-1"));
        var pooled = provider("p-1", "Official", "official", Boolean.TRUE);
        var unpooledA = provider("p-2", "Legacy-A", null, Boolean.TRUE);
        var unpooledB = provider("p-3", "Legacy-B", " ", null);
        var disabledUnpooled = provider("p-4", "Disabled-Legacy", null, Boolean.FALSE);
        when(providerStore.listAll()).thenReturn(List.of(pooled, unpooledA, unpooledB, disabledUnpooled));

        var policy = validPolicy(true);
        var error = assertThrows(BadRequestException.class, () -> service.save(policy));
        assertTrue(error.getMessage().contains("Legacy-A"));
        assertTrue(error.getMessage().contains("Legacy-B"));
        assertFalse(error.getMessage().contains("Disabled-Legacy"));
    }

    @Test
    void allowsEnablingPolicyWhenAllEnabledProvidersHavePoolsAndPopulatesDefaults() {
        var service = serviceWithUser(admin("admin-1"));
        when(providerStore.listAll()).thenReturn(List.of(
                provider("p-1", "Official", "official", Boolean.TRUE),
                provider("p-2", "Neolink", "coding", Boolean.TRUE),
                provider("p-3", "Disabled-Legacy", null, Boolean.FALSE)));

        var policy = validPolicy(true);
        policy.quotaErrorKeywords = List.of();
        policy.overflowCircuitBreaker = null;

        var saved = service.save(policy);

        assertEquals(Boolean.TRUE, saved.enabled);
        assertEquals(GatewayRoutingPolicyService.DEFAULT_QUOTA_ERROR_KEYWORDS, saved.quotaErrorKeywords);
        assertNotNull(saved.overflowCircuitBreaker);
        assertEquals(3, saved.overflowCircuitBreaker.consecutiveQuotaFailures);
        assertEquals(2, saved.overflowCircuitBreaker.openMinutes);

        var captor = ArgumentCaptor.forClass(GatewayRoutingPolicyConfig.class);
        verify(policyStore).save(captor.capture());
        verify(routingEngine).invalidate();
        assertEquals(Boolean.TRUE, captor.getValue().enabled);
    }

    @Test
    void rejectsNonPositiveCircuitBreakerValues() {
        var service = serviceWithUser(admin("admin-1"));
        var policy = validPolicy(false);
        policy.overflowCircuitBreaker = new GatewayOverflowCircuitBreakerConfig();
        policy.overflowCircuitBreaker.consecutiveQuotaFailures = 0;
        policy.overflowCircuitBreaker.openMinutes = 2;

        assertThrows(BadRequestException.class, () -> service.save(policy));
    }

    @Test
    void saveRequestMapsFieldsAndReturnsView() {
        var service = serviceWithUser(admin("admin-1"));
        when(providerStore.listAll()).thenReturn(List.of(provider("p-1", "Official", "official", Boolean.TRUE)));

        var request = new GatewayRoutingPolicyRequest();
        request.enabled = Boolean.TRUE;
        request.quotaErrorKeywords = List.of("custom quota msg");
        var ext = new GatewayPlaneRuleView();
        ext.plane = "external";
        ext.primaryPools = List.of("coding");
        ext.overflowEnabled = Boolean.TRUE;
        ext.overflowPools = List.of("official");
        ext.missingModelPolicy = "strict";
        var ag = new GatewayPlaneRuleView();
        ag.plane = "agent";
        ag.primaryPools = List.of("official");
        ag.overflowEnabled = Boolean.FALSE;
        request.planes = List.of(ext, ag);
        request.overflowCircuitBreaker = new GatewayOverflowCircuitBreakerView();
        request.overflowCircuitBreaker.consecutiveQuotaFailures = 5;
        request.overflowCircuitBreaker.openMinutes = 4;

        var view = service.save(request, "admin-1");

        assertEquals(Boolean.TRUE, view.enabled);
        assertEquals(List.of("custom quota msg"), view.quotaErrorKeywords);
        assertEquals(GatewayRoutingConstants.MISSING_MODEL_STRICT, view.planes.getFirst().missingModelPolicy);
        assertEquals(5, view.overflowCircuitBreaker.consecutiveQuotaFailures);
        assertEquals(4, view.overflowCircuitBreaker.openMinutes);
    }

    private GatewayRoutingPolicyService serviceWithUser(User user) {
        var service = new GatewayRoutingPolicyService();
        policyStore = mock(GatewayRoutingPolicyStore.class);
        providerStore = mock(GatewayProviderStore.class);
        routingEngine = mock(GatewayRoutingEngine.class);
        var userStore = mock(UserStore.class);
        service.policyStore = policyStore;
        service.providerStore = providerStore;
        service.userStore = userStore;
        service.gatewayRoutingEngine = routingEngine;
        when(userStore.get(user.id)).thenReturn(Optional.of(user));
        when(providerStore.listAll()).thenReturn(List.of());
        return service;
    }

    private GatewayRoutingPolicyConfig validPolicy(boolean enabled) {
        var policy = new GatewayRoutingPolicyConfig();
        policy.enabled = enabled;
        policy.planes = List.of(externalRule(), agentRule());
        return policy;
    }

    private GatewayPlaneRule externalRule() {
        return planeRule(GatewayRoutingConstants.PLANE_EXTERNAL, List.of("coding"), true, List.of("official"));
    }

    private GatewayPlaneRule agentRule() {
        return planeRule(GatewayRoutingConstants.PLANE_AGENT, List.of("official"), false, List.of());
    }

    private GatewayPlaneRule planeRule(String plane, List<String> primaryPools, boolean overflowEnabled, List<String> overflowPools) {
        var rule = new GatewayPlaneRule();
        rule.plane = plane;
        rule.primaryPools = primaryPools;
        rule.overflowEnabled = overflowEnabled;
        rule.overflowPools = overflowPools;
        return rule;
    }

    private GatewayProviderConfig provider(String id, String name, String pool, Boolean enabled) {
        var provider = new GatewayProviderConfig();
        provider.id = id;
        provider.name = name;
        provider.pool = pool;
        provider.enabled = enabled;
        return provider;
    }

    private User admin(String id) {
        var user = new User();
        user.id = id;
        user.role = "admin";
        return user;
    }

    private User user(String id) {
        var user = new User();
        user.id = id;
        user.role = "user";
        return user;
    }
}
