package ai.core.llm;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * @author stephen
 */
public final class LLMModelContextRegistry {
    private static final Logger LOGGER = LoggerFactory.getLogger(LLMModelContextRegistry.class);
    private static final String RESOURCE_PATH = "/model_prices_and_context_window.json";
    // Gateway-only models rarely carry a window. Guessing small is far more expensive than guessing
    // large: a wrong-large guess costs one rejected request that the agent recovers from, while a
    // wrong-small guess compresses a healthy turn into thrash.
    private static final int DEFAULT_MAX_INPUT_TOKENS = 1_000_000;
    private static final int DEFAULT_MAX_OUTPUT_TOKENS = 4096;
    private static final ZoneId SHANGHAI = ZoneId.of("Asia/Shanghai");
    private static final String[] MODEL_PREFIXES = {"azure/", "openai/", "anthropic/", "bedrock/"};
    private static final String[] STRIP_PREFIXES = {"azure/", "openai/", "anthropic/", "bedrock/", "deepseek/", "gemini/", "vertex_ai/", "openrouter/", "litellm/"};
    private static final String[] MEDIA_PREFIXES = {"gemini/", "vertex_ai/", "azure/", "openai/"};

    private static volatile LLMModelContextRegistry instance;

    public static LLMModelContextRegistry getInstance() {
        if (instance == null) {
            synchronized (LLMModelContextRegistry.class) {
                if (instance == null) {
                    instance = new LLMModelContextRegistry();
                }
            }
        }
        return instance;
    }

    // Peak hours follow the DeepSeek peak/off-peak scheme: Beijing time 9:00-12:00 and 14:00-18:00 on weekdays only,
    // which is the official UTC 01:00-04:00 and 06:00-10:00, Monday through Friday.
    public static boolean isPeakHour(Instant when) {
        var time = when.atZone(SHANGHAI);
        var day = time.getDayOfWeek();
        if (day == DayOfWeek.SATURDAY || day == DayOfWeek.SUNDAY) {
            return false;
        }
        var hour = time.getHour();
        return hour >= 9 && hour < 12 || hour >= 14 && hour < 18;
    }

    /** Installs the live catalog used to size gateway-only ids; without it they fall back to the bundled defaults. */
    public static void setExternalContextWindowProvider(ModelContextWindowProvider provider) {
        ExternalModelContextWindows.setProvider(provider);
    }

    private final Map<String, ModelInfo> modelInfoMap = new ConcurrentHashMap<>();

    private LLMModelContextRegistry() {
        loadModelInfo();
    }

    private void loadModelInfo() {
        try (var is = getClass().getResourceAsStream(RESOURCE_PATH)) {
            if (is == null) {
                LOGGER.warn("Model context registry resource not found: {}", RESOURCE_PATH);
                return;
            }

            var mapper = new ObjectMapper();
            var root = mapper.readTree(is);

            var fieldNames = root.fieldNames();
            while (fieldNames.hasNext()) {
                var modelName = fieldNames.next();
                var modelNode = root.get(modelName);

                // Skip sample_spec
                if ("sample_spec".equals(modelName)) {
                    continue;
                }

                var maxInputTokens = getIntOrDefault(modelNode, "max_input_tokens", getIntOrDefault(modelNode, "max_tokens", DEFAULT_MAX_INPUT_TOKENS));
                var maxOutputTokens = getIntOrDefault(modelNode, "max_output_tokens", getIntOrDefault(modelNode, "max_tokens", DEFAULT_MAX_OUTPUT_TOKENS));
                var provider = getTextOrNull(modelNode, "litellm_provider");
                var mode = getTextOrNull(modelNode, "mode");
                var inputCostPerToken = getDoubleOrDefault(modelNode, "input_cost_per_token", 0.0);
                var outputCostPerToken = getDoubleOrDefault(modelNode, "output_cost_per_token", 0.0);
                var cacheReadInputTokenCost = getDoubleOrDefault(modelNode, "cache_read_input_token_cost",
                    getDoubleOrDefault(modelNode, "input_cost_per_token_cache_hit", inputCostPerToken));
                var cacheCreationInputTokenCost = getDoubleOrDefault(modelNode, "cache_creation_input_token_cost",
                    inputCostPerToken);
                // Optional peak-hour price multiplier (e.g. DeepSeek 2026-08 peak/off-peak pricing); 1.0 = no peak pricing.
                var peakPriceMultiplier = getDoubleOrDefault(modelNode, "peak_price_multiplier", 1.0);
                var offPeakPricing = readOffPeakPricing(modelNode, inputCostPerToken, outputCostPerToken,
                    cacheReadInputTokenCost, cacheCreationInputTokenCost);
                var supportsVision = getBooleanOrNull(modelNode, "supports_vision");
                var supportsPdfInput = getBooleanOrNull(modelNode, "supports_pdf_input");
                var supportsVideoInput = getBooleanOrNull(modelNode, "supports_video_input");
                var supportsAudioInput = getBooleanOrNull(modelNode, "supports_audio_input");
                var mediaMode = "video_generation".equals(mode) || "image_generation".equals(mode);
                var outputCostPerImage = getDoubleOrNull(modelNode, "output_cost_per_image");
                // bedrock chat models carry a compute output_cost_per_second that is not media pricing — only read for media modes
                var outputCostPerSecond = mediaMode ? getDoubleOrNull(modelNode, "output_cost_per_second") : null;
                var inputCostPerImageToken = getDoubleOrNull(modelNode, "input_cost_per_image_token");
                var outputCostPerImageToken = getDoubleOrNull(modelNode, "output_cost_per_image_token");
                // gemini omni style video output: output tokens are split by modality and the video ones are priced apart
                var outputCostPerVideoToken = getDoubleOrNull(modelNode, "output_cost_per_video_token");

                modelInfoMap.put(modelName, new ModelInfo(maxInputTokens, maxOutputTokens, provider, mode,
                    inputCostPerToken, outputCostPerToken, cacheReadInputTokenCost, cacheCreationInputTokenCost,
                    peakPriceMultiplier, supportsVision, supportsPdfInput, supportsVideoInput, supportsAudioInput,
                    outputCostPerImage, outputCostPerSecond, inputCostPerImageToken, outputCostPerImageToken,
                    outputCostPerVideoToken, offPeakPricing));
            }

            LOGGER.debug("Loaded {} model entries from context registry", modelInfoMap.size());
        } catch (IOException e) {
            LOGGER.error("Failed to load model context registry", e);
        }
    }

    private int getIntOrDefault(JsonNode node, String field, int defaultValue) {
        var fieldNode = node.get(field);
        return fieldNode != null && fieldNode.isNumber() ? fieldNode.asInt() : defaultValue;
    }

    private OffPeakPricing readOffPeakPricing(JsonNode modelNode, double inputCost, double outputCost,
                                              double cachedInputCost, double cacheCreationInputCost) {
        var pricing = modelNode.get("off_peak_pricing");
        if (pricing == null || !pricing.isObject()) return null;
        var windows = new ArrayList<PricingWindow>();
        var configuredWindows = pricing.get("windows");
        if (configuredWindows != null && configuredWindows.isArray()) {
            configuredWindows.forEach(window -> windows.addAll(readPricingWindows(window)));
        } else {
            windows.addAll(readPricingWindows(pricing));
        }
        var offPeakInputCost = getDoubleOrDefault(pricing, "input_cost_per_token", inputCost);
        var defaultCreationCost = pricing.has("input_cost_per_token") ? offPeakInputCost : cacheCreationInputCost;
        return new OffPeakPricing(offPeakInputCost,
            getDoubleOrDefault(pricing, "output_cost_per_token", outputCost),
            getDoubleOrDefault(pricing, "cache_read_input_token_cost", cachedInputCost),
            getDoubleOrDefault(pricing, "cache_creation_input_token_cost", defaultCreationCost),
            List.copyOf(windows));
    }

    private List<PricingWindow> readPricingWindows(JsonNode window) {
        var weekdays = new ArrayList<DayOfWeek>();
        var configuredWeekdays = window.get("weekdays");
        if (configuredWeekdays != null && configuredWeekdays.isArray()) {
            for (var day : configuredWeekdays) {
                weekdays.add(day.isNumber() ? DayOfWeek.of(day.asInt()) : DayOfWeek.valueOf(day.asText().toUpperCase(Locale.ROOT)));
            }
        }
        var hours = window.get("hours_utc");
        if (hours == null) return List.of();
        var ranges = new ArrayList<String>();
        if (hours.isArray()) {
            hours.forEach(range -> ranges.add(range.asText()));
        } else {
            ranges.add(hours.asText());
        }
        var windows = new ArrayList<PricingWindow>();
        for (var range : ranges) {
            var times = range.split("-");
            windows.add(new PricingWindow(List.copyOf(weekdays), LocalTime.parse(times[0]), LocalTime.parse(times[1])));
        }
        return windows;
    }

    private double getDoubleOrDefault(JsonNode node, String field, double defaultValue) {
        var fieldNode = node.get(field);
        return fieldNode != null && fieldNode.isNumber() ? fieldNode.asDouble() : defaultValue;
    }

    private Double getDoubleOrNull(JsonNode node, String field) {
        var fieldNode = node.get(field);
        return fieldNode != null && fieldNode.isNumber() ? fieldNode.asDouble() : null;
    }

    private Boolean getBooleanOrNull(JsonNode node, String field) {
        var fieldNode = node.get(field);
        return fieldNode != null && fieldNode.isBoolean() ? fieldNode.asBoolean() : null;
    }

    private String getTextOrNull(JsonNode node, String field) {
        var fieldNode = node.get(field);
        return fieldNode != null && fieldNode.isTextual() ? fieldNode.asText() : null;
    }

    public int getMaxInputTokens(String modelName) {
        var info = getModelInfo(modelName);
        int resolved = info != null ? info.maxInputTokens() : DEFAULT_MAX_INPUT_TOKENS;
        int learned = LearnedContextWindows.resolve(modelName);
        return learned > 0 && learned < resolved ? learned : resolved;
    }

    /** Max input tokens for the model, from the bundled registry, the live catalog, or a lower learned limit; 0 = unknown. */
    public int contextWindow(String modelName) {
        if (modelName == null) return 0;
        int resolved;
        var info = getModelInfo(modelName);
        if (info != null && info.contextWindow() > 0) {
            resolved = info.contextWindow();
        } else {
            resolved = ExternalModelContextWindows.resolve(modelName);
        }
        int learned = LearnedContextWindows.resolve(modelName);
        if (learned <= 0) return resolved;
        return resolved <= 0 || learned < resolved ? learned : resolved;
    }

    public ModelInfo getModelInfo(String modelName) {
        if (modelName == null) return null;
        var info = modelInfoMap.get(modelName);
        if (info != null) return info;

        // routing-convention names (e.g. azure/responses/gpt-5-mini) are not litellm keys; drop the marker segment
        if (modelName.contains("responses/")) {
            info = getModelInfo(modelName.replaceFirst("responses/", ""));
            if (info != null) return info;
        }

        // Try stripping a known provider prefix (litellm also keys many models without it)
        for (var prefix : STRIP_PREFIXES) {
            if (modelName.startsWith(prefix)) {
                info = modelInfoMap.get(modelName.substring(prefix.length()));
                if (info != null) return info;
                break;
            }
        }

        // Try with common prefixes for Azure/other providers
        for (var prefix : MODEL_PREFIXES) {
            info = modelInfoMap.get(prefix + modelName);
            if (info != null) return info;
        }

        // Try to find a matching base model (e.g., gpt-4o-2024-05-13 -> gpt-4o)
        var baseName = extractBaseModelName(modelName);
        return baseName.equals(modelName) ? null : modelInfoMap.get(baseName);
    }

    private String extractBaseModelName(String modelName) {
        // Remove date-based version suffixes (e.g., -2024-05-13)
        var result = modelName.replaceAll("-\\d{4}-\\d{2}-\\d{2}$", "");

        // Remove preview/beta suffixes
        result = result.replaceAll("-preview$", "");
        result = result.replaceAll("-beta$", "");

        return result;
    }

    public boolean hasModel(String modelName) {
        return getModelInfo(modelName) != null;
    }

    public Double estimateCostUsd(String modelName, long inputTokens, long outputTokens, long cachedInputTokens) {
        return estimateCostUsd(modelName, inputTokens, outputTokens, cachedInputTokens, 0L, Instant.now());
    }

    public Double estimateCostUsd(String modelName, long inputTokens, long outputTokens, long cachedInputTokens, Instant when) {
        return estimateCostUsd(modelName, inputTokens, outputTokens, cachedInputTokens, 0L, when);
    }

    public Double estimateCostUsd(String modelName, long inputTokens, long outputTokens, long cachedInputTokens,
                                  long cacheCreationTokens) {
        return estimateCostUsd(modelName, inputTokens, outputTokens, cachedInputTokens, cacheCreationTokens, Instant.now());
    }

    public Double estimateCostUsd(String modelName, long inputTokens, long outputTokens, long cachedInputTokens,
                                  long cacheCreationTokens, Instant when) {
        var info = getModelInfo(modelName);
        if (info == null) return null;

        var safeInputTokens = Math.max(inputTokens, 0);
        var safeOutputTokens = Math.max(outputTokens, 0);
        var safeCachedTokens = Math.min(Math.max(cachedInputTokens, 0), safeInputTokens);
        var maxCreationTokens = Math.max(0L, safeInputTokens - safeCachedTokens);
        var safeCreationTokens = Math.min(Math.max(cacheCreationTokens, 0), maxCreationTokens);
        var uncachedInputTokens = Math.max(0L, safeInputTokens - safeCachedTokens - safeCreationTokens);
        var offPeak = info.offPeakPricing();
        if (offPeak != null && offPeak.windows().stream().anyMatch(window -> window.contains(when))) {
            return uncachedInputTokens * offPeak.inputCostPerToken()
                + safeCachedTokens * offPeak.cacheReadInputTokenCost()
                + safeCreationTokens * offPeak.cacheCreationInputTokenCost()
                + safeOutputTokens * offPeak.outputCostPerToken();
        }
        var multiplier = info.peakPriceMultiplier() > 0 && isPeakHour(when) ? info.peakPriceMultiplier() : 1.0;

        return (uncachedInputTokens * info.inputCostPerToken()
            + safeCachedTokens * info.cacheReadInputTokenCost()
            + safeCreationTokens * info.cacheCreationInputTokenCost()
            + safeOutputTokens * info.outputCostPerToken()) * multiplier;
    }

    public int size() {
        return modelInfoMap.size();
    }

    /**
     * Image generation estimate. Token detail path first (gpt-image style):
     *   textInput x input_cost_per_token + imageInput x input_cost_per_image_token + output x output_cost_per_image_token.
     * Falls back to per-image pricing when token details or token prices are unavailable:
     *   imageCount x output_cost_per_image. Null when neither path can price the request.
     */
    public MediaCostEstimate estimateImageCost(String modelName, Integer inputTextTokens, Integer inputImageTokens,
                                               Integer outputTokens, Integer imageCount) {
        var entry = findMediaEntry(modelName);
        if (entry == null) return null;
        var info = entry.info();
        if (info.inputCostPerImageToken() != null && info.outputCostPerImageToken() != null
                && (inputTextTokens != null || inputImageTokens != null || outputTokens != null)) {
            var textIn = safeInt(inputTextTokens);
            var imageIn = safeInt(inputImageTokens);
            var output = safeInt(outputTokens);
            var cost = textIn * info.inputCostPerToken()
                    + imageIn * info.inputCostPerImageToken()
                    + output * info.outputCostPerImageToken();
            return new MediaCostEstimate(cost, entry.key(), outputTokens == null ? null : (double) outputTokens, "token");
        }
        if (imageCount != null && imageCount > 0 && info.outputCostPerImage() != null) {
            return new MediaCostEstimate(info.outputCostPerImage() * imageCount, entry.key(), (double) imageCount, "image");
        }
        return null;
    }

    public Double estimateImageCostUsd(String modelName, Integer inputTextTokens, Integer inputImageTokens,
                                       Integer outputTokens, Integer imageCount) {
        var estimate = estimateImageCost(modelName, inputTextTokens, inputImageTokens, outputTokens, imageCount);
        return estimate == null ? null : estimate.costUsd();
    }

    /**
     * Video generation estimate. Token detail path first (gemini omni style, where usage splits output tokens by
     * modality): inputTokens x input_cost_per_token + videoOutputTokens x output_cost_per_video_token
     * + the remaining text output tokens x output_cost_per_token.
     * Falls back to per-second pricing: seconds x output_cost_per_second. Null when neither path can price it.
     */
    public MediaCostEstimate estimateVideoCost(String modelName, Integer seconds, Integer inputTokens,
                                               Integer outputTokens, Integer videoTokens) {
        var entry = findMediaEntry(modelName);
        if (entry == null) return null;
        var info = entry.info();
        if (videoTokens != null && videoTokens > 0 && info.outputCostPerVideoToken() != null) {
            var video = safeInt(videoTokens);
            var textOutput = Math.max(safeInt(outputTokens) - video, 0);
            var cost = safeInt(inputTokens) * info.inputCostPerToken()
                    + video * info.outputCostPerVideoToken()
                    + textOutput * info.outputCostPerToken();
            return new MediaCostEstimate(cost, entry.key(), (double) video, "video_token");
        }
        if (seconds == null || seconds <= 0 || info.outputCostPerSecond() == null) return null;
        return new MediaCostEstimate(info.outputCostPerSecond() * seconds, entry.key(), (double) seconds, "second");
    }

    public Double estimateVideoCostUsd(String modelName, Integer seconds, Integer inputTokens,
                                       Integer outputTokens, Integer videoTokens) {
        var estimate = estimateVideoCost(modelName, seconds, inputTokens, outputTokens, videoTokens);
        return estimate == null ? null : estimate.costUsd();
    }

    // Media catalogs are keyed with provider prefixes (gemini/veo-3.1-generate-001, azure/gpt-image-2) while
    // upstream model names are usually bare (veo-3.1-generate-001, gpt-image-2).
    private MediaEntry findMediaEntry(String modelName) {
        if (modelName == null || modelName.isBlank()) return null;
        var info = modelInfoMap.get(modelName);
        if (info != null) return new MediaEntry(modelName, info);
        for (var prefix : MEDIA_PREFIXES) {
            if (modelName.startsWith(prefix)) {
                var bare = modelName.substring(prefix.length());
                info = modelInfoMap.get(bare);
                if (info != null) return new MediaEntry(bare, info);
                break;
            }
        }
        for (var prefix : MEDIA_PREFIXES) {
            var prefixed = prefix + modelName;
            info = modelInfoMap.get(prefixed);
            if (info != null) return new MediaEntry(prefixed, info);
        }
        info = getModelInfo(modelName);
        return info == null ? null : new MediaEntry(modelName, info);
    }

    private int safeInt(Integer value) {
        return value == null ? 0 : Math.max(value, 0);
    }

    public record ModelInfo(
            int maxInputTokens,
            int maxOutputTokens,
            String provider,
            String mode,
            double inputCostPerToken,
            double outputCostPerToken,
            double cacheReadInputTokenCost,
            double cacheCreationInputTokenCost,
            double peakPriceMultiplier,
            Boolean supportsVision,
            Boolean supportsPdfInput,
            Boolean supportsVideoInput,
            Boolean supportsAudioInput,
            Double outputCostPerImage,
            Double outputCostPerSecond,
            Double inputCostPerImageToken,
            Double outputCostPerImageToken,
            Double outputCostPerVideoToken,
            OffPeakPricing offPeakPricing) {
        public int contextWindow() {
            return maxInputTokens;
        }
    }

    public record MediaCostEstimate(Double costUsd, String pricingModelId, Double units, String unitType) {
    }

    public record OffPeakPricing(double inputCostPerToken, double outputCostPerToken, double cacheReadInputTokenCost,
                                 double cacheCreationInputTokenCost, List<PricingWindow> windows) {
    }

    public record PricingWindow(List<DayOfWeek> weekdays, LocalTime start, LocalTime end) {
        boolean contains(Instant when) {
            var utc = when.atZone(ZoneOffset.UTC);
            if (!weekdays.isEmpty() && !weekdays.contains(utc.getDayOfWeek())) return false;
            var time = utc.toLocalTime();
            if (start.equals(end)) return true;
            if (start.isBefore(end)) return !time.isBefore(start) && time.isBefore(end);
            return !time.isBefore(start) || time.isBefore(end);
        }
    }

    private record MediaEntry(String key, ModelInfo info) {
    }
}
