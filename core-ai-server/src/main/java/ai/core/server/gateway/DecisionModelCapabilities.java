package ai.core.server.gateway;

import ai.core.llm.LLMModelContextRegistry;
import ai.core.server.domain.GatewayModelConfig;
import ai.core.server.domain.GatewayProviderConfig;
import core.framework.web.exception.BadRequestException;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Computes effective multimodal input capabilities for decision models. Explicit model flags take
 * precedence; null falls back to {@link LLMModelContextRegistry} seed metadata for Gemini Decisions
 * models, while non-Gemini protocols and legacy routes ({@code model == null}) support text only.
 *
 * @author stephen
 */
final class DecisionModelCapabilities {
    private static final List<String> TEXT_ONLY = List.of("text");

    static List<String> supportedModalities(GatewayProviderConfig provider, GatewayModelConfig model) {
        if (provider == null || model == null) return TEXT_ONLY;
        String protocol;
        try {
            protocol = DecisionProviderAdapterFactory.protocol(provider);
        } catch (BadRequestException e) {
            return TEXT_ONLY;
        }
        if (!DecisionProviderAdapterFactory.GEMINI_DECISIONS.equals(protocol)) return TEXT_ONLY;
        var seed = lookupSeed(model);
        var modalities = new ArrayList<String>(5);
        modalities.add("text");
        if (resolveFlag(model.supportsVision, seed == null ? null : seed.supportsVision())) modalities.add("image");
        if (resolveFlag(model.supportsAudio, seed == null ? null : seed.supportsAudioInput())) modalities.add("audio");
        if (resolveFlag(model.supportsVideo, seed == null ? null : seed.supportsVideoInput())) modalities.add("video");
        if (resolveFlag(model.supportsFile, seed == null ? null : seed.supportsPdfInput())) modalities.add("document");
        return List.copyOf(modalities);
    }

    static boolean supportsAll(GatewayProviderConfig provider, GatewayModelConfig model, Set<String> requiredModalities) {
        if (requiredModalities == null || requiredModalities.isEmpty()) return true;
        return supportedModalities(provider, model).containsAll(requiredModalities);
    }

    static String firstUnsupportedModality(GatewayProviderConfig provider, GatewayModelConfig model, Set<String> requiredModalities) {
        if (requiredModalities == null || requiredModalities.isEmpty()) return null;
        var supported = supportedModalities(provider, model);
        for (var modality : requiredModalities) {
            if (!supported.contains(modality)) return modality;
        }
        return null;
    }

    static GatewayRoute selectCapableRoute(List<GatewayRoutingEngine.RegisteredGatewayModel> candidates,
                                           Set<String> requiredModalities) {
        return candidates.stream()
                .filter(route -> supportsAll(route.provider(), route.model(), requiredModalities))
                .findFirst()
                .map(route -> new GatewayRoute(route.provider(), route.model().upstreamModel, route.model()))
                .orElseThrow(() -> new BadRequestException("no enabled decision model supports required modalities: "
                        + String.join(", ", requiredModalities), "MULTIMODAL_NOT_SUPPORTED"));
    }

    private static LLMModelContextRegistry.ModelInfo lookupSeed(GatewayModelConfig model) {
        var registry = LLMModelContextRegistry.getInstance();
        var info = lookupByName(registry, model.upstreamModel);
        if (info != null) return info;
        return lookupByName(registry, model.modelId);
    }

    private static LLMModelContextRegistry.ModelInfo lookupByName(LLMModelContextRegistry registry, String name) {
        if (name == null || name.isBlank()) return null;
        var trimmed = name.trim();
        var direct = registry.getModelInfo(trimmed);
        if (direct != null) return direct;
        return trimmed.contains("/") ? null : registry.getModelInfo("gemini/" + trimmed);
    }

    private static boolean resolveFlag(Boolean explicit, Boolean seedValue) {
        if (explicit != null) return explicit;
        return Boolean.TRUE.equals(seedValue);
    }

    private DecisionModelCapabilities() {
    }
}
