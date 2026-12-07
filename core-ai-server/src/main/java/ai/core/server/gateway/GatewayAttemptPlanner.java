package ai.core.server.gateway;

import ai.core.api.server.gateway.GatewayRoutingConstants;
import ai.core.server.domain.GatewayModelConfig;
import ai.core.server.domain.GatewayPlaneRule;
import ai.core.server.domain.GatewayRoutingPolicyConfig;
import core.framework.web.exception.BadRequestException;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.function.BiPredicate;
import java.util.function.Predicate;

import static ai.core.server.gateway.GatewaySupport.hasText;

/**
 * Pure planner that resolves ordered upstream candidates for a gateway request under traffic-plane rules.
 *
 * @author stephen
 */
final class GatewayAttemptPlanner {
    static final String OVERFLOW_REASON_MISSING_MODEL_DIRECT = GatewayRoutingConstants.FALLBACK_REASON_MISSING_MODEL_DIRECT;

    static boolean isPolicyActiveFor(GatewayRoutingPolicyConfig policy, GatewayEndpointType endpoint) {
        if (policy == null || !Boolean.TRUE.equals(policy.enabled) || endpoint == null) return false;
        var scoped = policy.scopedEndpoints == null || policy.scopedEndpoints.isEmpty()
                ? GatewayRoutingConstants.DEFAULT_SCOPED_ENDPOINTS
                : policy.scopedEndpoints;
        return scoped.contains(endpoint.id);
    }

    static GatewayPlaneRule findRule(GatewayRoutingPolicyConfig policy, GatewayTrafficPlane plane) {
        if (policy == null || policy.planes == null || plane == null) return null;
        for (var rule : policy.planes) {
            if (rule != null && plane.wireName().equalsIgnoreCase(rule.plane)) return rule;
        }
        return null;
    }

    GatewayAttemptPlan plan(GatewayRoutingEngine engine, GatewayRoutingEngine.Snapshot snapshot, String requestedModel,
                            GatewayEndpointType endpoint, GatewayTrafficPlane plane, PlanOptions options) {
        if (plane == null) throw new BadRequestException("traffic plane is required");
        if (endpoint == null) throw new BadRequestException("gateway endpoint is required");
        BiPredicate<String, String> healthPredicate = options == null || options.isUnhealthy() == null
                ? (providerId, modelId) -> false
                : options.isUnhealthy();
        BiPredicate<String, String> quotaCooldownPredicate = options == null || options.isQuotaCooledDown() == null
                ? (providerId, modelId) -> false
                : options.isQuotaCooledDown();
        var overflowAllowed = options == null || options.overflowAllowed();

        if (!isPolicyActiveFor(snapshot.policy(), endpoint)) {
            var route = engine.routeSnapshot(snapshot, requestedModel, endpoint);
            var modelId = route.model() != null ? route.model().modelId : requestedModel;
            var attempt = new PlannedAttempt(route.provider(), modelId, route.upstreamModel(), route.model(),
                    route.provider().pool, false, AttemptStage.LEGACY);
            return new GatewayAttemptPlan(plane, List.of(), List.of(attempt), List.of(), List.of(attempt), false, null);
        }

        if (snapshot.providers().isEmpty()) {
            throw new BadRequestException("no enabled gateway providers configured");
        }
        var rule = findRule(snapshot.policy(), plane);
        if (rule == null) {
            throw new BadRequestException("no routing rule configured, plane=" + plane.wireName() + ", model=" + requestedModel);
        }

        var primaryPools = rule.primaryPools == null ? List.<String>of() : List.copyOf(rule.primaryPools);
        var officialCanonical = GatewayPoolCatalog.officialCanonicalModels(snapshot);
        var context = new PlanContext(snapshot, officialCanonical, endpoint, plane, rule, primaryPools, healthPredicate,
                quotaCooldownPredicate, overflowAllowed);

        if (!hasText(requestedModel)) {
            return planDefaultModel(context);
        }

        var primaryQuery = new GatewayPoolCatalog.MatchQuery(requestedModel, primaryPools, endpoint, true, false, AttemptStage.PRIMARY_POOL);
        var primary = GatewayPoolCatalog.matchModelInPools(snapshot, officialCanonical, primaryQuery);
        if (primary.isEmpty()) {
            primary = handlePrimaryMiss(context, requestedModel);
            if (primary.isEmpty()) {
                return handleUnresolvedPrimary(context, requestedModel);
            }
        }
        return buildPrimaryHitPlan(context, primary);
    }

    /**
     * Chat-capable candidates a plane can route, resolved the same way a request is: the primary pools, plus
     * the overflow pools when the plane lets a model missing from them go straight there. Model catalogs are
     * built from this, so a listed model is never rejected at call time.
     */
    List<PlannedAttempt> chatCandidates(GatewayRoutingEngine.Snapshot snapshot, GatewayTrafficPlane plane) {
        var rule = findRule(snapshot.policy(), plane);
        if (rule == null || rule.primaryPools == null || rule.primaryPools.isEmpty()) return List.of();
        var officialCanonical = GatewayPoolCatalog.officialCanonicalModels(snapshot);
        Predicate<GatewayModelConfig> chat = model -> GatewayRouteSupport.supportsEndpoint(model, GatewayEndpointType.CHAT_COMPLETIONS)
                || GatewayRouteSupport.supportsEndpoint(model, GatewayEndpointType.RESPONSES);
        var candidates = new ArrayList<>(GatewayPoolCatalog.allPoolCandidates(snapshot, officialCanonical,
                List.copyOf(rule.primaryPools), chat, AttemptStage.PRIMARY_POOL));
        var overflowPools = rule.overflowPools == null ? List.<String>of() : List.copyOf(rule.overflowPools);
        if (plane == GatewayTrafficPlane.EXTERNAL && !overflowPools.isEmpty()
                && GatewayRoutingConstants.MISSING_MODEL_ALLOW_OFFICIAL_DIRECT.equals(rule.missingModelPolicy)) {
            candidates.addAll(GatewayPoolCatalog.allPoolCandidates(snapshot, officialCanonical, overflowPools, chat,
                    AttemptStage.CROSS_POOL_OVERFLOW));
        }
        return GatewayPoolCatalog.deduplicate(candidates);
    }

    String defaultChatModelId(GatewayRoutingEngine.Snapshot snapshot, GatewayTrafficPlane plane) {
        var rule = findRule(snapshot.policy(), plane);
        if (rule == null || rule.primaryPools == null || rule.primaryPools.isEmpty()) return null;
        var primaryPools = List.copyOf(rule.primaryPools);
        var officialCanonical = GatewayPoolCatalog.officialCanonicalModels(snapshot);
        var candidates = GatewayPoolCatalog.allPoolCandidates(snapshot, officialCanonical, primaryPools,
                model -> GatewayRouteSupport.supportsEndpoint(model, GatewayEndpointType.CHAT_COMPLETIONS)
                        || GatewayRouteSupport.supportsEndpoint(model, GatewayEndpointType.RESPONSES),
                AttemptStage.PRIMARY_POOL);
        if (candidates.isEmpty()) return null;
        if (hasText(rule.defaultChatModelId)) {
            for (var candidate : candidates) {
                if (rule.defaultChatModelId.equals(candidate.modelId())) return rule.defaultChatModelId;
            }
        }
        return selectDefaultModelId(candidates);
    }

    private GatewayAttemptPlan planDefaultModel(PlanContext context) {
        List<PlannedAttempt> primary = List.of();
        if (hasText(context.rule().defaultChatModelId)) {
            var query = new GatewayPoolCatalog.MatchQuery(context.rule().defaultChatModelId, context.primaryPools(),
                    context.endpoint(), false, false, AttemptStage.PRIMARY_POOL);
            primary = GatewayPoolCatalog.matchModelInPools(context.snapshot(), context.officialCanonical(), query);
        }
        if (primary.isEmpty()) {
            var all = GatewayPoolCatalog.allPoolCandidates(context.snapshot(), context.officialCanonical(), context.primaryPools(),
                    model -> GatewayRouteSupport.supportsEndpoint(model, context.endpoint()),
                    AttemptStage.PRIMARY_POOL);
            if (!all.isEmpty()) {
                var selectedModelId = selectDefaultModelId(all);
                primary = all.stream().filter(attempt -> selectedModelId.equals(attempt.modelId())).toList();
            }
        }
        if (primary.isEmpty()) {
            throw new BadRequestException("model is required, plane=" + context.plane().wireName()
                    + ", pools=" + context.primaryPools());
        }
        return buildPrimaryHitPlan(context, primary);
    }

    private String selectDefaultModelId(List<PlannedAttempt> candidates) {
        for (var candidate : candidates) {
            if (candidate.modelConfig() != null && Boolean.TRUE.equals(candidate.modelConfig().isDefault)) {
                return candidate.modelId();
            }
        }
        return candidates.getFirst().modelId();
    }

    private List<PlannedAttempt> handlePrimaryMiss(PlanContext context, String requestedModel) {
        if (GatewayPoolCatalog.existsInPoolsAnyEndpoint(context.snapshot(), context.officialCanonical(),
                requestedModel, context.primaryPools(), true)) {
            throw new BadRequestException("gateway model does not support endpoint, model=" + requestedModel
                    + ", endpoint=" + context.endpoint().id
                    + ", plane=" + context.plane().wireName()
                    + ", pools=" + context.primaryPools());
        }
        if (GatewayPoolCatalog.isExplicitlyDisabled(context.snapshot(), requestedModel, context.primaryPools())) {
            throw new BadRequestException("gateway model is disabled, model=" + requestedModel
                    + ", plane=" + context.plane().wireName()
                    + ", pools=" + context.primaryPools());
        }
        if (context.endpoint() == GatewayEndpointType.MESSAGES) {
            return resolveMessagesFallback(context);
        }
        return List.of();
    }

    private List<PlannedAttempt> resolveMessagesFallback(PlanContext context) {
        if (hasText(context.rule().messagesFallbackModelId)) {
            var query = new GatewayPoolCatalog.MatchQuery(context.rule().messagesFallbackModelId, context.primaryPools(),
                    GatewayEndpointType.MESSAGES, false, false, AttemptStage.PRIMARY_POOL);
            return GatewayPoolCatalog.matchModelInPools(context.snapshot(), context.officialCanonical(), query);
        }
        var all = GatewayPoolCatalog.allPoolCandidates(context.snapshot(), context.officialCanonical(), context.primaryPools(),
                model -> GatewayRouteSupport.supportsEndpoint(model, GatewayEndpointType.MESSAGES)
                        && Boolean.TRUE.equals(model.messagesFallback),
                AttemptStage.PRIMARY_POOL);
        if (all.isEmpty()) return List.of();
        var fallbackModelId = all.getFirst().modelId();
        return all.stream().filter(attempt -> fallbackModelId.equals(attempt.modelId())).toList();
    }

    private GatewayAttemptPlan handleUnresolvedPrimary(PlanContext context, String requestedModel) {
        if (context.plane() == GatewayTrafficPlane.AGENT) {
            throw new BadRequestException("model is not available in agent pool, model=" + requestedModel
                    + ", plane=" + context.plane().wireName()
                    + ", pools=" + context.primaryPools());
        }
        var overflowPools = context.rule().overflowPools == null ? List.<String>of() : List.copyOf(context.rule().overflowPools);
        if (context.overflowAllowed()
                && GatewayRoutingConstants.MISSING_MODEL_ALLOW_OFFICIAL_DIRECT.equals(context.rule().missingModelPolicy)
                && !overflowPools.isEmpty()) {
            var query = new GatewayPoolCatalog.MatchQuery(requestedModel, overflowPools, context.endpoint(),
                    false, true, AttemptStage.MISSING_MODEL_DIRECT);
            var direct = GatewayPoolCatalog.matchModelInPools(context.snapshot(), context.officialCanonical(), query);
            if (!direct.isEmpty()) {
                var orderedDirect = orderHealthyFirst(direct, context.isUnhealthy());
                return new GatewayAttemptPlan(context.plane(), context.primaryPools(), List.of(), orderedDirect,
                        orderedDirect, true, OVERFLOW_REASON_MISSING_MODEL_DIRECT);
            }
            if (GatewayPoolCatalog.existsInPoolsAnyEndpoint(context.snapshot(), context.officialCanonical(),
                    requestedModel, overflowPools, false)) {
                throw new BadRequestException("gateway model does not support endpoint, model=" + requestedModel
                        + ", endpoint=" + context.endpoint().id
                        + ", plane=" + context.plane().wireName()
                        + ", pools=" + overflowPools);
            }
        }
        throw new BadRequestException("model is not available in external pool, model=" + requestedModel
                + ", plane=" + context.plane().wireName()
                + ", pools=" + context.primaryPools());
    }

    private GatewayAttemptPlan buildPrimaryHitPlan(PlanContext context, List<PlannedAttempt> primary) {
        var inPool = new ArrayList<PlannedAttempt>(primary);
        inPool.addAll(expandInPoolFallbacks(context, primary));
        var dedupedInPool = GatewayPoolCatalog.deduplicate(inPool);

        if (context.plane() == GatewayTrafficPlane.AGENT) {
            var orderedAgent = orderHealthyFirst(dedupedInPool, context.isUnhealthy());
            return new GatewayAttemptPlan(context.plane(), context.primaryPools(), orderedAgent, List.of(),
                    orderedAgent, true, null);
        }

        var overflow = List.<PlannedAttempt>of();
        var overflowPools = context.rule().overflowPools == null ? List.<String>of() : List.copyOf(context.rule().overflowPools);
        if (context.overflowAllowed() && Boolean.TRUE.equals(context.rule().overflowEnabled) && !overflowPools.isEmpty()) {
            var canonicalModelId = primary.getFirst().modelId();
            var query = new GatewayPoolCatalog.MatchQuery(canonicalModelId, overflowPools, context.endpoint(),
                    false, true, AttemptStage.CROSS_POOL_OVERFLOW);
            var rawOverflow = GatewayPoolCatalog.matchModelInPools(context.snapshot(), context.officialCanonical(), query);
            overflow = GatewayPoolCatalog.excludeExisting(rawOverflow, dedupedInPool);
        }

        var orderedPrimary = orderHealthyFirst(dedupedInPool, context.isUnhealthy());
        var orderedOverflow = orderHealthyFirst(overflow, context.isUnhealthy());
        var merged = mergeAcrossPools(context, orderedPrimary, orderedOverflow);
        return new GatewayAttemptPlan(context.plane(), context.primaryPools(), orderedPrimary, orderedOverflow,
                merged, true, null);
    }

    private List<PlannedAttempt> expandInPoolFallbacks(PlanContext context, List<PlannedAttempt> primary) {
        var primaryConfig = primary.getFirst().modelConfig();
        if (primaryConfig == null || primaryConfig.fallbackModelIds == null || primaryConfig.fallbackModelIds.isEmpty()) {
            return List.of();
        }
        var primaryModelId = primary.getFirst().modelId();
        var seen = new HashSet<String>();
        seen.add(primaryModelId);
        var result = new ArrayList<PlannedAttempt>();
        for (var fallbackId : primaryConfig.fallbackModelIds) {
            if (!hasText(fallbackId) || !seen.add(fallbackId)) continue;
            var query = new GatewayPoolCatalog.MatchQuery(fallbackId, context.primaryPools(), context.endpoint(),
                    false, false, AttemptStage.IN_POOL_FALLBACK_MODEL);
            result.addAll(GatewayPoolCatalog.matchModelInPools(context.snapshot(), context.officialCanonical(), query));
        }
        return result;
    }

    private List<PlannedAttempt> orderHealthyFirst(List<PlannedAttempt> candidates, BiPredicate<String, String> isUnhealthy) {
        if (candidates.size() <= 1) return candidates;
        var healthy = new ArrayList<PlannedAttempt>();
        var unhealthy = new ArrayList<PlannedAttempt>();
        partitionByHealth(candidates, isUnhealthy, healthy, unhealthy);
        healthy.addAll(unhealthy);
        return List.copyOf(healthy);
    }

    /**
     * Under QUOTA_ONLY only a quota cooldown justifies skipping the primary pool before the first attempt;
     * an outage cooldown must stay ahead of the overflow chain, otherwise a 5xx on the primary would
     * silently spend official-pool money.
     */
    private List<PlannedAttempt> mergeAcrossPools(PlanContext context, List<PlannedAttempt> primary, List<PlannedAttempt> overflow) {
        if (overflow.isEmpty()) return primary;
        if (GatewayRoutingConstants.OVERFLOW_TRIGGER_QUOTA_AND_OUTAGE.equals(context.rule().overflowTrigger)) {
            return mergeHealthyFirst(primary, overflow, context.isUnhealthy());
        }
        var beforeOverflow = new ArrayList<PlannedAttempt>();
        var quotaCooledDown = new ArrayList<PlannedAttempt>();
        for (var candidate : primary) {
            if (isQuotaCooledDown(candidate, context.isQuotaCooledDown())) quotaCooledDown.add(candidate);
            else beforeOverflow.add(candidate);
        }
        var merged = new ArrayList<PlannedAttempt>(beforeOverflow);
        merged.addAll(overflow);
        merged.addAll(quotaCooledDown);
        return List.copyOf(merged);
    }

    private List<PlannedAttempt> mergeHealthyFirst(List<PlannedAttempt> primary, List<PlannedAttempt> overflow,
                                                   BiPredicate<String, String> isUnhealthy) {
        var healthy = new ArrayList<PlannedAttempt>();
        var unhealthy = new ArrayList<PlannedAttempt>();
        partitionByHealth(primary, isUnhealthy, healthy, unhealthy);
        partitionByHealth(overflow, isUnhealthy, healthy, unhealthy);
        healthy.addAll(unhealthy);
        return List.copyOf(healthy);
    }

    private void partitionByHealth(List<PlannedAttempt> candidates, BiPredicate<String, String> isUnhealthy,
                                   List<PlannedAttempt> healthy, List<PlannedAttempt> unhealthy) {
        for (var candidate : candidates) {
            if (isUnhealthy(candidate, isUnhealthy)) unhealthy.add(candidate);
            else healthy.add(candidate);
        }
    }

    private boolean isUnhealthy(PlannedAttempt candidate, BiPredicate<String, String> isUnhealthy) {
        var providerKey = GatewayModelFailover.providerKey(candidate.provider());
        return hasText(providerKey) && hasText(candidate.modelId()) && isUnhealthy.test(providerKey, candidate.modelId());
    }

    private boolean isQuotaCooledDown(PlannedAttempt candidate, BiPredicate<String, String> isQuotaCooledDown) {
        var providerKey = GatewayModelFailover.providerKey(candidate.provider());
        return hasText(providerKey) && hasText(candidate.modelId()) && isQuotaCooledDown.test(providerKey, candidate.modelId());
    }

    record PlanOptions(BiPredicate<String, String> isUnhealthy, BiPredicate<String, String> isQuotaCooledDown,
                       boolean overflowAllowed) {
    }

    private record PlanContext(
            GatewayRoutingEngine.Snapshot snapshot,
            Map<String, GatewayModelConfig> officialCanonical,
            GatewayEndpointType endpoint,
            GatewayTrafficPlane plane,
            GatewayPlaneRule rule,
            List<String> primaryPools,
            BiPredicate<String, String> isUnhealthy,
            BiPredicate<String, String> isQuotaCooledDown,
            boolean overflowAllowed) {
    }
}
