package ai.core.server.gateway;

import ai.core.api.server.gateway.GatewayProviderRequest;
import ai.core.api.server.gateway.GatewayProviderView;
import ai.core.api.server.gateway.GatewayRoutingConstants;
import ai.core.server.domain.GatewayModelConfig;
import ai.core.server.domain.GatewayProviderConfig;
import core.framework.web.exception.BadRequestException;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import static ai.core.server.gateway.GatewaySupport.isBlank;
import static ai.core.server.gateway.GatewaySupport.trimToNull;

/**
 * Normalizes and validates provider pool, billing, and model-binding fields, and guards
 * official-pool explicit model rows referenced by {@code BINDINGS} providers.
 *
 * @author stephen
 */
final class GatewayProviderPoolSupport {
    private static final Pattern POOL_PATTERN = Pattern.compile(GatewayRoutingConstants.POOL_PATTERN);

    static void validateRequest(GatewayProviderRequest request) {
        if (request.pool != null && !request.pool.isBlank()) {
            validatePoolName(request.pool.trim());
        }
        if (request.poolPriority != null && request.poolPriority < 0) {
            throw new BadRequestException("poolPriority must not be negative");
        }
        if (request.billingMode != null && !request.billingMode.isBlank()) {
            normalizeBillingMode(request.billingMode);
        }
        if (request.monthlyFixedCostUsd != null && request.monthlyFixedCostUsd < 0) {
            throw new BadRequestException("monthlyFixedCostUsd must not be negative");
        }
        if (request.modelManagementMode != null && !request.modelManagementMode.isBlank()) {
            normalizeModelManagementMode(request.modelManagementMode);
        }
    }

    static void apply(GatewayProviderConfig entity, GatewayProviderRequest request, boolean existing,
                      GatewayProviderStore providerStore, GatewayModelStore modelStore) {
        if (request.pool != null) entity.pool = normalizePool(request.pool);
        if (request.poolPriority != null) entity.poolPriority = request.poolPriority;
        if (entity.poolPriority == null) entity.poolPriority = GatewayRoutingConstants.DEFAULT_POOL_PRIORITY;
        if (request.billingMode != null) entity.billingMode = normalizeBillingMode(request.billingMode);
        if (entity.billingMode == null) entity.billingMode = GatewayRoutingConstants.BILLING_PAY_PER_TOKEN;
        if (request.monthlyFixedCostUsd != null) entity.monthlyFixedCostUsd = request.monthlyFixedCostUsd;
        if (request.modelManagementMode != null) {
            entity.modelManagementMode = normalizeModelManagementMode(request.modelManagementMode);
        }
        if (entity.modelManagementMode == null) {
            entity.modelManagementMode = GatewayRoutingConstants.MODEL_MANAGEMENT_EXPLICIT_ROWS;
        }
        applyModelBindings(entity, request, existing, providerStore, modelStore);
    }

    static void applyToView(GatewayProviderView view, GatewayProviderConfig entity) {
        view.pool = entity.pool;
        view.poolPriority = entity.poolPriority;
        view.billingMode = entity.billingMode;
        view.monthlyFixedCostUsd = entity.monthlyFixedCostUsd;
        view.modelManagementMode = entity.modelManagementMode;
        view.modelBindings = entity.modelBindings;
    }

    static void rejectExplicitModelRowOnBindingsProvider(GatewayProviderConfig provider) {
        if (isBindingsMode(provider)) {
            throw new BadRequestException("provider uses BINDINGS modelManagementMode and does not accept explicit model rows: "
                    + provider.name);
        }
    }

    static void rejectDeleteIfReferencedByBindings(String modelRowId, GatewayModelStore modelStore,
                                                   GatewayProviderStore providerStore) {
        if (modelStore == null || providerStore == null) return;
        var existing = modelStore.get(modelRowId).orElse(null);
        if (existing == null || isBlank(existing.modelId)) return;

        var providers = providerStore.listAll();
        var officialIds = officialExplicitProviderIds(providers);
        if (!officialIds.contains(existing.providerId)) return;

        var hasOtherOfficialRow = modelStore.listByModelId(existing.modelId).stream()
                .anyMatch(model -> !existing.id.equals(model.id)
                        && !Boolean.FALSE.equals(model.enabled)
                        && officialIds.contains(model.providerId));
        if (hasOtherOfficialRow) return;

        var referencing = new ArrayList<String>();
        for (var provider : providers) {
            if (provider.modelBindings != null
                    && isBindingsMode(provider)
                    && provider.modelBindings.containsKey(existing.modelId)) {
                referencing.add(isBlank(provider.name) ? provider.id : provider.name);
            }
        }
        if (!referencing.isEmpty()) {
            throw new BadRequestException("cannot delete last official pool model row '" + existing.modelId
                    + "', still referenced by BINDINGS provider(s): " + String.join(", ", referencing));
        }
    }

    static boolean isBindingsMode(GatewayProviderConfig provider) {
        return provider != null && GatewayRoutingConstants.MODEL_MANAGEMENT_BINDINGS.equals(provider.modelManagementMode);
    }

    static boolean isOfficialExplicitProvider(GatewayProviderConfig provider) {
        return provider != null
                && !Boolean.FALSE.equals(provider.enabled)
                && GatewayRoutingConstants.POOL_OFFICIAL.equals(provider.pool)
                && !isBindingsMode(provider);
    }

    private static void applyModelBindings(GatewayProviderConfig entity, GatewayProviderRequest request, boolean existing,
                                           GatewayProviderStore providerStore, GatewayModelStore modelStore) {
        if (!isBindingsMode(entity)) {
            if (request.modelBindings != null && !request.modelBindings.isEmpty()) {
                throw new BadRequestException("modelBindings can only be configured when modelManagementMode is BINDINGS");
            }
            entity.modelBindings = null;
            return;
        }
        if (existing && modelStore != null && !modelStore.listByProviderId(entity.id).isEmpty()) {
            throw new BadRequestException("cannot use BINDINGS modelManagementMode while provider still has explicit model rows: "
                    + entity.name);
        }
        var rawBindings = request.modelBindings != null ? request.modelBindings : entity.modelBindings;
        var normalized = normalizeBindings(rawBindings);
        if (normalized.isEmpty()) {
            throw new BadRequestException("modelBindings must not be empty when modelManagementMode is BINDINGS");
        }
        validateBindingsAgainstOfficialPool(normalized.keySet(), providerStore, modelStore);
        entity.modelBindings = normalized;
    }

    private static Map<String, String> normalizeBindings(Map<String, String> rawBindings) {
        if (rawBindings == null || rawBindings.isEmpty()) return Map.of();
        var normalized = new LinkedHashMap<String, String>();
        for (var entry : rawBindings.entrySet()) {
            var modelId = trimToNull(entry.getKey());
            var upstreamModel = trimToNull(entry.getValue());
            if (modelId == null) throw new BadRequestException("modelBindings key (modelId) must not be blank");
            if (upstreamModel == null) {
                throw new BadRequestException("modelBindings upstreamModel must not be blank for modelId: " + modelId);
            }
            normalized.put(modelId, upstreamModel);
        }
        return normalized;
    }

    private static void validateBindingsAgainstOfficialPool(Set<String> modelIds,
                                                            GatewayProviderStore providerStore,
                                                            GatewayModelStore modelStore) {
        var officialIds = officialExplicitProviderIds(providerStore.listAll());
        var officialModels = enabledOfficialModelIds(officialIds, modelStore);
        var missing = new ArrayList<String>();
        for (var modelId : modelIds) {
            if (!officialModels.contains(modelId)) missing.add(modelId);
        }
        if (!missing.isEmpty()) {
            throw new BadRequestException("modelBindings references modelId(s) not enabled in official pool: "
                    + String.join(", ", missing));
        }
    }

    private static Set<String> officialExplicitProviderIds(List<GatewayProviderConfig> providers) {
        var ids = new HashSet<String>();
        for (var provider : providers) {
            if (isOfficialExplicitProvider(provider) && !isBlank(provider.id)) {
                ids.add(provider.id);
            }
        }
        return ids;
    }

    private static Set<String> enabledOfficialModelIds(Set<String> officialProviderIds, GatewayModelStore modelStore) {
        if (officialProviderIds.isEmpty() || modelStore == null) return Set.of();
        var result = new HashSet<String>();
        for (GatewayModelConfig model : modelStore.listAll()) {
            if (!Boolean.FALSE.equals(model.enabled)
                    && !isBlank(model.modelId)
                    && officialProviderIds.contains(model.providerId)) {
                result.add(model.modelId);
            }
        }
        return result;
    }

    private static String normalizePool(String pool) {
        var value = trimToNull(pool);
        if (value == null) return null;
        validatePoolName(value);
        return value;
    }

    private static void validatePoolName(String pool) {
        if (!POOL_PATTERN.matcher(pool).matches()) {
            throw new BadRequestException("invalid pool name: " + pool + " (must match " + GatewayRoutingConstants.POOL_PATTERN + ")");
        }
    }

    private static String normalizeBillingMode(String billingMode) {
        var value = trimToNull(billingMode);
        if (value == null) return GatewayRoutingConstants.BILLING_PAY_PER_TOKEN;
        var normalized = value.toUpperCase(Locale.ROOT);
        return switch (normalized) {
            case GatewayRoutingConstants.BILLING_PAY_PER_TOKEN,
                 GatewayRoutingConstants.BILLING_SUBSCRIPTION,
                 GatewayRoutingConstants.BILLING_CREDIT -> normalized;
            default -> throw new BadRequestException("unsupported billingMode: " + billingMode);
        };
    }

    private static String normalizeModelManagementMode(String mode) {
        var value = trimToNull(mode);
        if (value == null) return GatewayRoutingConstants.MODEL_MANAGEMENT_EXPLICIT_ROWS;
        var normalized = value.toUpperCase(Locale.ROOT);
        return switch (normalized) {
            case GatewayRoutingConstants.MODEL_MANAGEMENT_EXPLICIT_ROWS,
                 GatewayRoutingConstants.MODEL_MANAGEMENT_BINDINGS -> normalized;
            default -> throw new BadRequestException("unsupported modelManagementMode: " + mode);
        };
    }

    private GatewayProviderPoolSupport() {
    }
}
