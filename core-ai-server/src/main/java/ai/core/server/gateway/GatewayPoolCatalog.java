package ai.core.server.gateway;

import ai.core.api.server.gateway.GatewayRoutingConstants;
import ai.core.server.domain.GatewayModelConfig;
import ai.core.server.domain.GatewayProviderConfig;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

import static ai.core.server.gateway.GatewaySupport.hasText;

/**
 * Pool-scoped candidate lookup, canonical official metadata indexing, and deterministic ordering
 * used by {@link GatewayAttemptPlanner}.
 *
 * @author stephen
 */
final class GatewayPoolCatalog {
    static Map<String, GatewayModelConfig> officialCanonicalModels(GatewayRoutingEngine.Snapshot snapshot) {
        return officialCanonicalModels(snapshot.providers(), snapshot.models());
    }

    static Map<String, GatewayModelConfig> officialCanonicalModels(List<GatewayProviderConfig> providers,
                                                                   List<GatewayModelConfig> models) {
        var officialProviders = new LinkedHashMap<String, GatewayProviderConfig>();
        for (var provider : providers) {
            if (GatewayProviderPoolSupport.isOfficialExplicitProvider(provider) && hasText(provider.id)) {
                officialProviders.putIfAbsent(provider.id, provider);
            }
        }
        if (officialProviders.isEmpty()) return Map.of();

        var candidates = new ArrayList<OfficialModelCandidate>();
        for (var model : models) {
            if (Boolean.FALSE.equals(model.enabled) || !hasText(model.modelId) || !hasText(model.upstreamModel)) continue;
            var provider = officialProviders.get(model.providerId);
            if (provider != null) {
                candidates.add(new OfficialModelCandidate(provider, model));
            }
        }
        candidates.sort(Comparator
                .comparingLong((OfficialModelCandidate item) -> poolPriority(item.provider()))
                .thenComparingLong(item -> modelPriority(item.model()))
                .thenComparing(item -> nullToEmpty(item.provider().name))
                .thenComparing(item -> nullToEmpty(item.model().id)));

        var canonical = new LinkedHashMap<String, GatewayModelConfig>();
        for (var candidate : candidates) {
            canonical.putIfAbsent(candidate.model().modelId, candidate.model());
        }
        return canonical;
    }

    /**
     * Whether this provider can serve at least one of the given endpoints, i.e. whether it is a candidate for
     * pool routing on them. A provider that serves none of them (decision, image, video, audio only) is unaffected
     * by pool membership, so leaving it without a pool changes nothing for these endpoints.
     */
    static boolean servesAnyEndpoint(GatewayProviderConfig provider, List<GatewayModelConfig> models,
                                     Map<String, GatewayModelConfig> officialCanonical, List<GatewayEndpointType> endpoints) {
        if (provider == null || endpoints.isEmpty()) return false;
        if (GatewayProviderPoolSupport.isBindingsMode(provider)) {
            if (provider.modelBindings == null || provider.modelBindings.isEmpty()) return false;
            for (var modelId : provider.modelBindings.keySet()) {
                var canonical = officialCanonical.get(modelId);
                if (canonical != null && supportsAnyEndpoint(canonical, endpoints)) return true;
            }
            return false;
        }
        var hasEnabledRow = false;
        if (hasText(provider.id)) {
            for (var model : models) {
                if (model == null || !provider.id.equals(model.providerId)) continue;
                if (Boolean.FALSE.equals(model.enabled) || !hasText(model.modelId) || !hasText(model.upstreamModel)) continue;
                hasEnabledRow = true;
                if (supportsAnyEndpoint(model, endpoints)) return true;
            }
        }
        // a provider with no enabled model row is only reachable through its provider-level default models
        if (hasEnabledRow) return false;
        for (var endpoint : endpoints) {
            if (hasText(GatewayRouteSupport.defaultModel(provider, endpoint))) return true;
        }
        return false;
    }

    private static boolean supportsAnyEndpoint(GatewayModelConfig model, List<GatewayEndpointType> endpoints) {
        for (var endpoint : endpoints) {
            if (GatewayRouteSupport.supportsEndpoint(model, endpoint)) return true;
        }
        return false;
    }

    static List<PlannedAttempt> matchModelInPools(GatewayRoutingEngine.Snapshot snapshot,
                                                  Map<String, GatewayModelConfig> officialCanonical,
                                                  MatchQuery query) {
        if (query.pools().isEmpty() || !hasText(query.targetModel())) return List.of();
        var exact = collectMatches(snapshot, officialCanonical, query, false);
        if (!exact.isEmpty() || !query.allowPrefix()) return exact;
        return collectMatches(snapshot, officialCanonical, query, true);
    }

    static boolean existsInPoolsAnyEndpoint(GatewayRoutingEngine.Snapshot snapshot,
                                            Map<String, GatewayModelConfig> officialCanonical,
                                            String targetModel, List<String> pools, boolean allowPrefix) {
        var query = new MatchQuery(targetModel, pools, null, allowPrefix, false, AttemptStage.PRIMARY_POOL);
        return !matchModelInPools(snapshot, officialCanonical, query).isEmpty();
    }

    static List<PlannedAttempt> allPoolCandidates(GatewayRoutingEngine.Snapshot snapshot,
                                                  Map<String, GatewayModelConfig> officialCanonical,
                                                  List<String> pools,
                                                  Predicate<GatewayModelConfig> modelFilter,
                                                  AttemptStage stage) {
        var eligibleProviders = providersInPools(snapshot.providers(), pools);
        if (eligibleProviders.isEmpty()) return List.of();
        var modelsByProvider = enabledModelsByProvider(snapshot.models());
        var candidates = new ArrayList<SortableAttempt>();

        for (var provider : eligibleProviders) {
            var poolOrder = pools.indexOf(provider.pool);
            if (GatewayProviderPoolSupport.isBindingsMode(provider)) {
                addAllBindings(provider, poolOrder, officialCanonical, modelFilter, stage, candidates);
            } else {
                addAllExplicit(provider, poolOrder, modelsByProvider.getOrDefault(provider.id, List.of()),
                        modelFilter, stage, candidates);
            }
        }
        return sortAndDeduplicate(candidates);
    }

    static boolean isExplicitlyDisabled(GatewayRoutingEngine.Snapshot snapshot, String requestedModel, List<String> primaryPools) {
        var primaryProviderIds = new HashSet<String>();
        var providersById = new LinkedHashMap<String, GatewayProviderConfig>();
        for (var provider : snapshot.providers()) {
            if (hasText(provider.id)) {
                providersById.putIfAbsent(provider.id, provider);
                if (provider.pool != null && primaryPools.contains(provider.pool)) {
                    primaryProviderIds.add(provider.id);
                }
            }
        }

        boolean hasDisabledInPrimary = false;
        boolean hasEnabledInPrimary = false;
        boolean hasAnyDisabled = false;
        boolean hasAnyEnabled = false;
        for (var model : snapshot.models()) {
            if (!hasText(model.modelId)) continue;
            var provider = providersById.get(model.providerId);
            boolean inPrimary = primaryProviderIds.contains(model.providerId);
            if (!matchesDisabledCandidate(requestedModel, model.modelId, provider, inPrimary)) continue;
            boolean disabled = Boolean.FALSE.equals(model.enabled);
            if (inPrimary) {
                hasDisabledInPrimary = hasDisabledInPrimary || disabled;
                hasEnabledInPrimary = hasEnabledInPrimary || !disabled;
            }
            if (disabled) hasAnyDisabled = true;
            else if (provider != null) hasAnyEnabled = true;
        }
        return hasDisabledInPrimary && !hasEnabledInPrimary || hasAnyDisabled && !hasAnyEnabled;
    }

    static List<PlannedAttempt> deduplicate(List<PlannedAttempt> candidates) {
        var seen = new HashSet<CandidateKey>();
        var result = new ArrayList<PlannedAttempt>(candidates.size());
        for (var candidate : candidates) {
            if (seen.add(candidateKey(candidate))) {
                result.add(candidate);
            }
        }
        return List.copyOf(result);
    }

    static List<PlannedAttempt> excludeExisting(List<PlannedAttempt> candidates, List<PlannedAttempt> existing) {
        var existingKeys = new HashSet<CandidateKey>();
        for (var candidate : existing) {
            existingKeys.add(candidateKey(candidate));
        }
        var filtered = new ArrayList<PlannedAttempt>();
        for (var candidate : candidates) {
            if (!existingKeys.contains(candidateKey(candidate))) {
                filtered.add(candidate);
            }
        }
        return List.copyOf(filtered);
    }

    private static List<PlannedAttempt> collectMatches(GatewayRoutingEngine.Snapshot snapshot,
                                                       Map<String, GatewayModelConfig> officialCanonical,
                                                       MatchQuery query, boolean prefixMatch) {
        var eligibleProviders = providersInPools(snapshot.providers(), query.pools());
        if (eligibleProviders.isEmpty()) return List.of();
        var modelsByProvider = enabledModelsByProvider(snapshot.models());
        var candidates = new ArrayList<SortableAttempt>();

        for (var provider : eligibleProviders) {
            var poolOrder = query.pools().indexOf(provider.pool);
            if (GatewayProviderPoolSupport.isBindingsMode(provider)) {
                collectBindingMatches(provider, poolOrder, officialCanonical, query, prefixMatch, candidates);
            } else {
                collectExplicitMatches(provider, poolOrder, modelsByProvider.getOrDefault(provider.id, List.of()),
                        query, prefixMatch, candidates);
            }
        }
        return sortAndDeduplicate(candidates);
    }

    private static void collectExplicitMatches(GatewayProviderConfig provider, int poolOrder, List<GatewayModelConfig> models,
                                               MatchQuery query, boolean prefixMatch, List<SortableAttempt> out) {
        for (var model : models) {
            if (query.endpoint() != null && !GatewayRouteSupport.supportsEndpoint(model, query.endpoint())) continue;
            if (!matchesModelName(provider, model.modelId, query.targetModel(), prefixMatch)) continue;
            out.add(new SortableAttempt(poolOrder,
                    new PlannedAttempt(provider, model.modelId, model.upstreamModel, model,
                            provider.pool, query.crossPoolOverflow(), query.stage())));
        }
    }

    private static void collectBindingMatches(GatewayProviderConfig provider, int poolOrder,
                                              Map<String, GatewayModelConfig> officialCanonical,
                                              MatchQuery query, boolean prefixMatch, List<SortableAttempt> out) {
        if (provider.modelBindings == null || provider.modelBindings.isEmpty()) return;
        for (var entry : provider.modelBindings.entrySet()) {
            var bindingKey = entry.getKey();
            var upstreamModel = entry.getValue();
            if (!hasText(bindingKey) || !hasText(upstreamModel)) continue;
            var canonical = officialCanonical.get(bindingKey);
            if (canonical == null) continue;
            if (query.endpoint() != null && !GatewayRouteSupport.supportsEndpoint(canonical, query.endpoint())) continue;
            if (!matchesModelName(provider, bindingKey, query.targetModel(), prefixMatch)) continue;
            out.add(new SortableAttempt(poolOrder,
                    new PlannedAttempt(provider, bindingKey, upstreamModel, canonical,
                            provider.pool, query.crossPoolOverflow(), query.stage())));
        }
    }

    private static void addAllBindings(GatewayProviderConfig provider, int poolOrder,
                                       Map<String, GatewayModelConfig> officialCanonical,
                                       Predicate<GatewayModelConfig> modelFilter, AttemptStage stage,
                                       List<SortableAttempt> out) {
        if (provider.modelBindings == null || provider.modelBindings.isEmpty()) return;
        for (var entry : provider.modelBindings.entrySet()) {
            var bindingKey = entry.getKey();
            var upstreamModel = entry.getValue();
            if (!hasText(bindingKey) || !hasText(upstreamModel)) continue;
            var canonical = officialCanonical.get(bindingKey);
            if (canonical == null || !modelFilter.test(canonical)) continue;
            out.add(new SortableAttempt(poolOrder,
                    new PlannedAttempt(provider, bindingKey, upstreamModel, canonical, provider.pool, false, stage)));
        }
    }

    private static void addAllExplicit(GatewayProviderConfig provider, int poolOrder, List<GatewayModelConfig> models,
                                       Predicate<GatewayModelConfig> modelFilter, AttemptStage stage,
                                       List<SortableAttempt> out) {
        for (var model : models) {
            if (!modelFilter.test(model)) continue;
            out.add(new SortableAttempt(poolOrder,
                    new PlannedAttempt(provider, model.modelId, model.upstreamModel, model, provider.pool, false, stage)));
        }
    }

    private static boolean matchesDisabledCandidate(String requestedModel, String modelId,
                                                    GatewayProviderConfig provider, boolean inPrimary) {
        if (requestedModel.equals(modelId)) return true;
        if (!inPrimary || provider == null || !hasText(provider.modelPrefix)) return false;
        var prefixed = provider.modelPrefix + modelId;
        return prefixed.equals(requestedModel);
    }

    private static List<GatewayProviderConfig> providersInPools(List<GatewayProviderConfig> providers, List<String> pools) {
        var result = new ArrayList<GatewayProviderConfig>();
        for (var provider : providers) {
            if (provider.pool != null && pools.contains(provider.pool)) {
                result.add(provider);
            }
        }
        return result;
    }

    private static Map<String, List<GatewayModelConfig>> enabledModelsByProvider(List<GatewayModelConfig> models) {
        var byProvider = new LinkedHashMap<String, List<GatewayModelConfig>>();
        for (var model : models) {
            if (Boolean.FALSE.equals(model.enabled) || !hasText(model.modelId) || !hasText(model.upstreamModel)
                    || !hasText(model.providerId)) {
                continue;
            }
            byProvider.computeIfAbsent(model.providerId, ignored -> new ArrayList<>()).add(model);
        }
        return byProvider;
    }

    private static boolean matchesModelName(GatewayProviderConfig provider, String modelId, String targetModel, boolean prefixMatch) {
        if (!prefixMatch) return targetModel.equals(modelId);
        if (!hasText(provider.modelPrefix)) return false;
        var prefixed = provider.modelPrefix + modelId;
        return prefixed.equals(targetModel);
    }

    private static List<PlannedAttempt> sortAndDeduplicate(List<SortableAttempt> sortable) {
        sortable.sort(Comparator
                .comparingInt(SortableAttempt::poolOrder)
                .thenComparingLong(item -> poolPriority(item.attempt().provider()))
                .thenComparingLong(item -> modelPriority(item.attempt().modelConfig()))
                .thenComparing(item -> nullToEmpty(item.attempt().provider().name))
                .thenComparing(item -> nullToEmpty(item.attempt().modelConfig() == null ? null : item.attempt().modelConfig().id)));
        var ordered = sortable.stream().map(SortableAttempt::attempt).toList();
        return deduplicate(ordered);
    }

    private static CandidateKey candidateKey(PlannedAttempt candidate) {
        return new CandidateKey(nullToEmpty(GatewayModelFailover.providerKey(candidate.provider())),
                nullToEmpty(candidate.upstreamModel()),
                nullToEmpty(candidate.modelId()));
    }

    private static long poolPriority(GatewayProviderConfig provider) {
        return provider == null || provider.poolPriority == null
                ? GatewayRoutingConstants.DEFAULT_POOL_PRIORITY
                : provider.poolPriority;
    }

    private static long modelPriority(GatewayModelConfig model) {
        return model == null || model.priority == null ? 100L : model.priority;
    }

    private static String nullToEmpty(String value) {
        return value == null ? "" : value;
    }

    private GatewayPoolCatalog() {
    }

    record MatchQuery(String targetModel, List<String> pools, GatewayEndpointType endpoint,
                      boolean allowPrefix, boolean crossPoolOverflow, AttemptStage stage) {
    }

    private record OfficialModelCandidate(GatewayProviderConfig provider, GatewayModelConfig model) {
    }

    private record SortableAttempt(int poolOrder, PlannedAttempt attempt) {
    }

    private record CandidateKey(String providerKey, String upstreamModel, String modelId) {
    }
}
