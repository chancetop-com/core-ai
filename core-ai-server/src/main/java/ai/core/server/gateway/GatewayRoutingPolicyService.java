package ai.core.server.gateway;

import ai.core.api.server.gateway.GatewayOverflowCircuitBreakerView;
import ai.core.api.server.gateway.GatewayPlaneRuleView;
import ai.core.api.server.gateway.GatewayRoutingConstants;
import ai.core.api.server.gateway.GatewayRoutingPolicyRequest;
import ai.core.api.server.gateway.GatewayRoutingPolicyView;
import ai.core.server.domain.GatewayModelConfig;
import ai.core.server.domain.GatewayOverflowCircuitBreakerConfig;
import ai.core.server.domain.GatewayPlaneRule;
import ai.core.server.domain.GatewayProviderConfig;
import ai.core.server.domain.GatewayRoutingPolicyConfig;
import ai.core.server.user.UserStore;
import core.framework.inject.Inject;
import core.framework.web.exception.BadRequestException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

import static ai.core.server.gateway.GatewaySupport.isBlank;
import static ai.core.server.gateway.GatewaySupport.trimToNull;

/**
 * Manages the gateway traffic-plane routing policy with strict save-time validation.
 *
 * @author stephen
 */
public class GatewayRoutingPolicyService {
    private static final Logger LOGGER = LoggerFactory.getLogger(GatewayRoutingPolicyService.class);

    static final List<String> DEFAULT_QUOTA_ERROR_KEYWORDS = List.of(
            "insufficient_quota",
            "credit balance",
            "quota exceeded",
            "insufficient balance",
            "billing hard limit",
            "rate limit",
            "too many requests",
            "余额不足",
            "额度不足",
            "配额不足");

    private static final Pattern POOL_PATTERN = Pattern.compile(GatewayRoutingConstants.POOL_PATTERN);

    static GatewayRoutingPolicyConfig defaultPolicyConfig() {
        var policy = new GatewayRoutingPolicyConfig();
        policy.enabled = Boolean.FALSE;
        policy.scopedEndpoints = List.copyOf(GatewayRoutingConstants.DEFAULT_SCOPED_ENDPOINTS);
        policy.planes = List.of(defaultExternalRule(), defaultAgentRule());
        policy.quotaErrorKeywords = List.copyOf(DEFAULT_QUOTA_ERROR_KEYWORDS);
        policy.overflowCircuitBreaker = defaultCircuitBreaker();
        return policy;
    }

    private static GatewayPlaneRule defaultExternalRule() {
        var rule = new GatewayPlaneRule();
        rule.plane = GatewayRoutingConstants.PLANE_EXTERNAL;
        rule.primaryPools = List.of(GatewayRoutingConstants.POOL_CODING);
        rule.overflowEnabled = Boolean.TRUE;
        rule.overflowPools = List.of(GatewayRoutingConstants.POOL_OFFICIAL);
        rule.overflowTrigger = GatewayRoutingConstants.OVERFLOW_TRIGGER_QUOTA_ONLY;
        rule.missingModelPolicy = GatewayRoutingConstants.MISSING_MODEL_ALLOW_OFFICIAL_DIRECT;
        return rule;
    }

    private static GatewayPlaneRule defaultAgentRule() {
        var rule = new GatewayPlaneRule();
        rule.plane = GatewayRoutingConstants.PLANE_AGENT;
        rule.primaryPools = List.of(GatewayRoutingConstants.POOL_OFFICIAL);
        rule.overflowEnabled = Boolean.FALSE;
        rule.overflowPools = List.of();
        rule.overflowTrigger = GatewayRoutingConstants.OVERFLOW_TRIGGER_QUOTA_ONLY;
        rule.missingModelPolicy = GatewayRoutingConstants.MISSING_MODEL_STRICT;
        return rule;
    }

    private static GatewayOverflowCircuitBreakerConfig defaultCircuitBreaker() {
        var config = new GatewayOverflowCircuitBreakerConfig();
        config.consecutiveQuotaFailures = GatewayRoutingConstants.DEFAULT_CONSECUTIVE_QUOTA_FAILURES;
        config.openMinutes = GatewayRoutingConstants.DEFAULT_OPEN_MINUTES;
        return config;
    }

    @Inject
    GatewayRoutingPolicyStore policyStore;

    @Inject
    GatewayProviderStore providerStore;

    @Inject
    GatewayModelStore modelStore;

    @Inject
    UserStore userStore;

    @Inject
    GatewayRoutingEngine gatewayRoutingEngine;

    public GatewayRoutingPolicyView get(String userId) {
        GatewayAdminGuard.requireAdmin(userStore, userId);
        return toView(get());
    }

    public GatewayRoutingPolicyConfig get() {
        return policyStore.get().orElseGet(this::defaultPolicy);
    }

    public void warnIfEnabledWithUnpooledProviders() {
        try {
            var policy = get();
            if (!Boolean.TRUE.equals(policy.enabled)) return;
            var unpooled = unpooledEnabledProviders(scopedEndpointsOf(policy));
            if (!unpooled.isEmpty()) {
                LOGGER.warn("gateway routing policy is enabled but enabled providers have no pool assigned, they will not "
                        + "participate in pool routing until a pool is assigned: {}", String.join(", ", unpooled));
            }
        } catch (Exception e) {
            LOGGER.warn("failed to check gateway routing policy pool assignment on startup", e);
        }
    }

    public GatewayRoutingPolicyView save(GatewayRoutingPolicyRequest request, String userId) {
        GatewayAdminGuard.requireAdmin(userStore, userId);
        if (request == null) throw new BadRequestException("routing policy request is required");
        return toView(save(fromRequest(request)));
    }

    public GatewayRoutingPolicyConfig save(GatewayRoutingPolicyConfig policy) {
        if (policy == null) throw new BadRequestException("routing policy is required");
        var normalized = normalizeAndValidate(policy);
        policyStore.save(normalized);
        if (gatewayRoutingEngine != null) gatewayRoutingEngine.invalidate();
        return normalized;
    }

    /**
     * Persists a policy that came out of an earlier {@link #normalizeAndValidate} pass, skipping validation.
     * Reserved for emergency guardrails that must not be blocked by an unrelated consistency check — the
     * overflow kill switch has to work even when a provider was left without a pool after the policy was enabled.
     */
    GatewayRoutingPolicyConfig saveNormalized(GatewayRoutingPolicyConfig normalized) {
        if (normalized == null) throw new BadRequestException("routing policy is required");
        policyStore.save(normalized);
        if (gatewayRoutingEngine != null) gatewayRoutingEngine.invalidate();
        return normalized;
    }

    GatewayRoutingPolicyConfig defaultPolicy() {
        return defaultPolicyConfig();
    }

    private GatewayRoutingPolicyConfig normalizeAndValidate(GatewayRoutingPolicyConfig input) {
        var normalized = new GatewayRoutingPolicyConfig();
        normalized.enabled = Boolean.TRUE.equals(input.enabled);
        normalized.scopedEndpoints = normalizeScopedEndpoints(input.scopedEndpoints);
        normalized.planes = normalizePlanes(input.planes);
        normalized.quotaErrorKeywords = normalizeQuotaKeywords(input.quotaErrorKeywords);
        normalized.overflowCircuitBreaker = normalizeCircuitBreaker(input.overflowCircuitBreaker);
        if (Boolean.TRUE.equals(normalized.enabled)) {
            validateNoUnpooledEnabledProviders(normalized.scopedEndpoints);
        }
        return normalized;
    }

    private List<String> normalizeScopedEndpoints(List<String> endpoints) {
        if (endpoints == null || endpoints.isEmpty()) {
            return List.copyOf(GatewayRoutingConstants.DEFAULT_SCOPED_ENDPOINTS);
        }
        return GatewayModelService.normalizeEndpointTypes(endpoints);
    }

    private List<GatewayPlaneRule> normalizePlanes(List<GatewayPlaneRule> inputPlanes) {
        if (inputPlanes == null || inputPlanes.isEmpty()) {
            throw new BadRequestException("routing policy must include both 'external' and 'agent' plane rules");
        }
        var byPlane = new LinkedHashMap<String, GatewayPlaneRule>();
        for (var rule : inputPlanes) {
            if (rule == null) throw new BadRequestException("plane rule must not be null");
            var plane = normalizePlane(rule.plane);
            if (byPlane.containsKey(plane)) {
                throw new BadRequestException("duplicate plane rule: " + plane);
            }
            byPlane.put(plane, normalizePlaneRule(plane, rule));
        }
        var missing = new ArrayList<String>();
        if (!byPlane.containsKey(GatewayRoutingConstants.PLANE_EXTERNAL)) missing.add(GatewayRoutingConstants.PLANE_EXTERNAL);
        if (!byPlane.containsKey(GatewayRoutingConstants.PLANE_AGENT)) missing.add(GatewayRoutingConstants.PLANE_AGENT);
        if (!missing.isEmpty()) {
            throw new BadRequestException("routing policy must include both 'external' and 'agent' plane rules, missing: " + String.join(", ", missing));
        }
        return List.of(byPlane.get(GatewayRoutingConstants.PLANE_EXTERNAL), byPlane.get(GatewayRoutingConstants.PLANE_AGENT));
    }

    private String normalizePlane(String plane) {
        var value = trimToNull(plane);
        if (value == null) throw new BadRequestException("plane is required");
        var normalized = value.toLowerCase(Locale.ROOT);
        if (!GatewayRoutingConstants.PLANE_EXTERNAL.equals(normalized) && !GatewayRoutingConstants.PLANE_AGENT.equals(normalized)) {
            throw new BadRequestException("unsupported plane: " + plane + " (allowed: external, agent)");
        }
        return normalized;
    }

    private GatewayPlaneRule normalizePlaneRule(String plane, GatewayPlaneRule input) {
        var rule = new GatewayPlaneRule();
        rule.plane = plane;
        rule.primaryPools = normalizePoolList(input.primaryPools, "primaryPools");
        rule.overflowPools = normalizePoolList(input.overflowPools, "overflowPools");
        rule.overflowEnabled = Boolean.TRUE.equals(input.overflowEnabled);
        rule.overflowTrigger = normalizeOverflowTrigger(input.overflowTrigger);
        rule.missingModelPolicy = normalizeMissingModelPolicy(input.missingModelPolicy);
        rule.messagesFallbackModelId = trimToNull(input.messagesFallbackModelId);
        rule.defaultChatModelId = trimToNull(input.defaultChatModelId);

        if (GatewayRoutingConstants.PLANE_AGENT.equals(plane)) {
            if (Boolean.TRUE.equals(rule.overflowEnabled) || !rule.overflowPools.isEmpty()) {
                throw new BadRequestException("agent plane only supports primary pools, disable overflow and clear overflowPools");
            }
        } else if (Boolean.TRUE.equals(rule.overflowEnabled) && rule.overflowPools.isEmpty()) {
            throw new BadRequestException("external plane requires non-empty overflowPools when overflowEnabled is true");
        }
        return rule;
    }

    private List<String> normalizePoolList(List<String> pools, String fieldName) {
        if (pools == null || pools.isEmpty()) return List.of();
        var result = new ArrayList<String>();
        for (var pool : pools) {
            var trimmed = trimToNull(pool);
            if (trimmed == null) continue;
            if (!POOL_PATTERN.matcher(trimmed).matches()) {
                throw new BadRequestException("invalid pool name in " + fieldName + ": " + pool);
            }
            if (!result.contains(trimmed)) result.add(trimmed);
        }
        return List.copyOf(result);
    }

    private String normalizeOverflowTrigger(String trigger) {
        var value = trimToNull(trigger);
        if (value == null) return GatewayRoutingConstants.OVERFLOW_TRIGGER_QUOTA_ONLY;
        var normalized = value.toUpperCase(Locale.ROOT);
        if (!GatewayRoutingConstants.OVERFLOW_TRIGGER_QUOTA_ONLY.equals(normalized)
                && !GatewayRoutingConstants.OVERFLOW_TRIGGER_QUOTA_AND_OUTAGE.equals(normalized)) {
            throw new BadRequestException("unsupported overflowTrigger: " + trigger);
        }
        return normalized;
    }

    private String normalizeMissingModelPolicy(String missingModelPolicy) {
        var value = trimToNull(missingModelPolicy);
        if (value == null) return GatewayRoutingConstants.MISSING_MODEL_ALLOW_OFFICIAL_DIRECT;
        var normalized = value.toLowerCase(Locale.ROOT);
        if (!GatewayRoutingConstants.MISSING_MODEL_ALLOW_OFFICIAL_DIRECT.equals(normalized)
                && !GatewayRoutingConstants.MISSING_MODEL_STRICT.equals(normalized)) {
            throw new BadRequestException("unsupported missingModelPolicy: " + missingModelPolicy);
        }
        return normalized;
    }

    private List<String> normalizeQuotaKeywords(List<String> keywords) {
        if (keywords == null || keywords.isEmpty()) {
            return List.copyOf(DEFAULT_QUOTA_ERROR_KEYWORDS);
        }
        var cleaned = keywords.stream()
                .map(GatewaySupport::trimToNull)
                .filter(value -> value != null)
                .distinct()
                .toList();
        return cleaned.isEmpty() ? List.copyOf(DEFAULT_QUOTA_ERROR_KEYWORDS) : cleaned;
    }

    private GatewayOverflowCircuitBreakerConfig normalizeCircuitBreaker(GatewayOverflowCircuitBreakerConfig input) {
        var config = new GatewayOverflowCircuitBreakerConfig();
        if (input != null && input.consecutiveQuotaFailures != null) {
            config.consecutiveQuotaFailures = input.consecutiveQuotaFailures;
        } else {
            config.consecutiveQuotaFailures = GatewayRoutingConstants.DEFAULT_CONSECUTIVE_QUOTA_FAILURES;
        }
        if (input != null && input.openMinutes != null) {
            config.openMinutes = input.openMinutes;
        } else {
            config.openMinutes = GatewayRoutingConstants.DEFAULT_OPEN_MINUTES;
        }
        if (config.consecutiveQuotaFailures <= 0) {
            throw new BadRequestException("overflowCircuitBreaker.consecutiveQuotaFailures must be positive");
        }
        if (config.openMinutes <= 0) {
            throw new BadRequestException("overflowCircuitBreaker.openMinutes must be positive");
        }
        return config;
    }

    private void validateNoUnpooledEnabledProviders(List<String> scopedEndpoints) {
        var unpooled = unpooledEnabledProviders(scopedEndpoints);
        if (!unpooled.isEmpty()) {
            throw new BadRequestException("cannot enable routing policy while enabled providers serving the scoped endpoints "
                    + "have no pool assigned: " + String.join(", ", unpooled));
        }
    }

    /**
     * Enabled providers that would silently drop out of routing for the scoped endpoints once the policy is on:
     * they serve at least one of those endpoints and have no pool. Providers that serve none of them (decision,
     * image, video, audio only) keep routing through the legacy path and are not reported.
     */
    private List<String> unpooledEnabledProviders(List<String> scopedEndpoints) {
        var endpoints = resolveEndpoints(scopedEndpoints);
        if (endpoints.isEmpty()) return List.of();
        var providers = providerStore.listAll();
        var models = modelStore == null ? List.<GatewayModelConfig>of() : modelStore.listAll();
        var officialCanonical = GatewayPoolCatalog.officialCanonicalModels(providers, models);
        return providers.stream()
                .filter(provider -> isUnpooledProviderServing(provider, models, officialCanonical, endpoints))
                .map(provider -> isBlank(provider.name) ? provider.id : provider.name)
                .toList();
    }

    private boolean isUnpooledProviderServing(GatewayProviderConfig provider, List<GatewayModelConfig> models,
                                              Map<String, GatewayModelConfig> officialCanonical,
                                              List<GatewayEndpointType> endpoints) {
        return !Boolean.FALSE.equals(provider.enabled) && isBlank(provider.pool)
                && GatewayPoolCatalog.servesAnyEndpoint(provider, models, officialCanonical, endpoints);
    }

    private List<String> scopedEndpointsOf(GatewayRoutingPolicyConfig policy) {
        return scopedEndpointIds(policy.scopedEndpoints);
    }

    private List<String> scopedEndpointIds(List<String> scopedEndpoints) {
        return scopedEndpoints == null || scopedEndpoints.isEmpty()
                ? GatewayRoutingConstants.DEFAULT_SCOPED_ENDPOINTS
                : scopedEndpoints;
    }

    private List<GatewayEndpointType> resolveEndpoints(List<String> scopedEndpoints) {
        var endpoints = new ArrayList<GatewayEndpointType>();
        for (var value : scopedEndpointIds(scopedEndpoints)) {
            if (value == null) continue;
            var endpoint = GatewayEndpointType.fromAlias(value);
            if (endpoint != null && !endpoints.contains(endpoint)) endpoints.add(endpoint);
        }
        return List.copyOf(endpoints);
    }

    private GatewayRoutingPolicyConfig fromRequest(GatewayRoutingPolicyRequest request) {
        var config = new GatewayRoutingPolicyConfig();
        config.enabled = request.enabled;
        config.scopedEndpoints = request.scopedEndpoints;
        config.planes = request.planes == null ? null : request.planes.stream().map(this::fromRuleView).toList();
        config.quotaErrorKeywords = request.quotaErrorKeywords;
        if (request.overflowCircuitBreaker != null) {
            var breaker = new GatewayOverflowCircuitBreakerConfig();
            breaker.consecutiveQuotaFailures = request.overflowCircuitBreaker.consecutiveQuotaFailures;
            breaker.openMinutes = request.overflowCircuitBreaker.openMinutes;
            config.overflowCircuitBreaker = breaker;
        }
        return config;
    }

    private GatewayPlaneRule fromRuleView(GatewayPlaneRuleView view) {
        if (view == null) return null;
        var rule = new GatewayPlaneRule();
        rule.plane = view.plane;
        rule.primaryPools = view.primaryPools;
        rule.overflowEnabled = view.overflowEnabled;
        rule.overflowPools = view.overflowPools;
        rule.overflowTrigger = view.overflowTrigger;
        rule.missingModelPolicy = view.missingModelPolicy;
        rule.messagesFallbackModelId = view.messagesFallbackModelId;
        rule.defaultChatModelId = view.defaultChatModelId;
        return rule;
    }

    private GatewayRoutingPolicyView toView(GatewayRoutingPolicyConfig config) {
        var view = new GatewayRoutingPolicyView();
        view.enabled = config.enabled;
        view.scopedEndpoints = config.scopedEndpoints;
        view.planes = config.planes == null ? List.of() : config.planes.stream().map(this::toRuleView).toList();
        view.quotaErrorKeywords = config.quotaErrorKeywords;
        view.unpooledProviders = unpooledEnabledProviders(scopedEndpointsOf(config));
        if (config.overflowCircuitBreaker != null) {
            var breaker = new GatewayOverflowCircuitBreakerView();
            breaker.consecutiveQuotaFailures = config.overflowCircuitBreaker.consecutiveQuotaFailures;
            breaker.openMinutes = config.overflowCircuitBreaker.openMinutes;
            view.overflowCircuitBreaker = breaker;
        }
        return view;
    }

    private GatewayPlaneRuleView toRuleView(GatewayPlaneRule rule) {
        var view = new GatewayPlaneRuleView();
        view.plane = rule.plane;
        view.primaryPools = rule.primaryPools;
        view.overflowEnabled = rule.overflowEnabled;
        view.overflowPools = rule.overflowPools;
        view.overflowTrigger = rule.overflowTrigger;
        view.missingModelPolicy = rule.missingModelPolicy;
        view.messagesFallbackModelId = rule.messagesFallbackModelId;
        view.defaultChatModelId = rule.defaultChatModelId;
        return view;
    }
}
