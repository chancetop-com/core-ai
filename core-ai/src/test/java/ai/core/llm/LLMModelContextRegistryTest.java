package ai.core.llm;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * @author stephen
 */
class LLMModelContextRegistryTest {
    private LLMModelContextRegistry registry;

    @BeforeEach
    void setUp() {
        // Ensure the registry is initialized before each test
        registry = LLMModelContextRegistry.getInstance();
    }

    @Test
    void testGetInstance() {
        assertNotNull(registry);
        assertTrue(registry.size() > 0, "Registry should have loaded models");
    }

    @Test
    void testGetMaxInputTokensGpt4o() {
        int maxTokens = registry.getMaxInputTokens("gpt-4o");
        assertEquals(128000, maxTokens);
    }

    @Test
    void testGetMaxOutputTokensGpt4o() {
        int maxOutputTokens = registry.getModelInfo("gpt-4o").maxOutputTokens();
        assertEquals(16384, maxOutputTokens);
    }

    @Test
    void testGetMaxInputTokensGpt4Turbo() {
        int maxTokens = registry.getMaxInputTokens("gpt-4-turbo");
        assertEquals(128000, maxTokens);
    }

    @Test
    void testGetMaxOutputTokensGpt4Turbo() {
        int maxOutputTokens = registry.getModelInfo("gpt-4o").maxOutputTokens();
        assertEquals(16384, maxOutputTokens);
    }

    @Test
    void testFuzzyMatchingWithDateSuffix() {
        // Should fall back to base model gpt-4o
        int maxTokens = registry.getMaxInputTokens("gpt-4o-2024-05-13");
        assertEquals(128000, maxTokens);
    }

    @Test
    void testUnknownModelReturnsDefault() {
        int maxTokens = registry.getMaxInputTokens("unknown-model-xyz");
        assertEquals(1_000_000, maxTokens);
    }

    @Test
    void learnedContextWindowWinsUntilCleared() {
        try {
            LearnedContextWindows.record("learned-model-xyz", 200_000);
            assertEquals(200_000, registry.contextWindow("learned-model-xyz"));
            assertEquals(200_000, registry.getMaxInputTokens("learned-model-xyz"));

            LearnedContextWindows.record("learned-model-xyz", 150_000);
            assertEquals(150_000, registry.contextWindow("learned-model-xyz"));

            LearnedContextWindows.record("learned-model-xyz", 300_000);
            assertEquals(150_000, registry.contextWindow("learned-model-xyz"), "learning never raises a window");
        } finally {
            LearnedContextWindows.clear();
        }
    }

    @Test
    void testHasModel() {
        assertTrue(registry.hasModel("gpt-4o"));
        assertTrue(registry.hasModel("gpt-4-turbo"));
        assertFalse(registry.hasModel("unknown-model-xyz"));
    }

    @Test
    void unknownModelUsesTheExternalContextWindowProvider() {
        try {
            LLMModelContextRegistry.setExternalContextWindowProvider(
                    model -> "kie-gpt-6.2-sol".equals(model) ? 922_000 : 0);

            assertEquals(922_000, registry.contextWindow("kie-gpt-6.2-sol"));
            assertEquals(0, registry.contextWindow("still-unknown"));
            assertEquals(128000, registry.contextWindow("gpt-4o"), "the bundled registry wins for known models");
        } finally {
            LLMModelContextRegistry.setExternalContextWindowProvider(null);
        }
    }

    @Test
    void testGetModelInfo() {
        var info = registry.getModelInfo("gpt-4o");
        assertNotNull(info);
        assertEquals(128000, info.maxInputTokens());
        assertEquals(16384, info.maxOutputTokens());
        assertEquals("openai", info.provider());
        assertEquals("chat", info.mode());
        assertEquals(2.5e-06, info.inputCostPerToken(), 1e-12);
        assertEquals(1e-05, info.outputCostPerToken(), 1e-12);
        assertEquals(1.25e-06, info.cacheReadInputTokenCost(), 1e-12);
    }

    @Test
    void testEstimateCostUsdWithCachedTokens() {
        var cost = registry.estimateCostUsd("gpt-4o", 1_000, 200, 400);

        assertNotNull(cost);
        assertEquals(0.004, cost, 0.0000001);
    }

    @Test
    void testEstimateCostUsdWithCacheCreationTokensChargesCreationRateWithoutDoubleCounting() {
        var info = registry.getModelInfo("claude-sonnet-4-5");
        assertNotNull(info);
        assertEquals(3.75e-06, info.cacheCreationInputTokenCost(), 1e-12);

        var cost = registry.estimateCostUsd("claude-sonnet-4-5", 1_000, 200, 300, 400);

        assertNotNull(cost);
        double expected = 300 * info.inputCostPerToken()
                + 300 * info.cacheReadInputTokenCost()
                + 400 * info.cacheCreationInputTokenCost()
                + 200 * info.outputCostPerToken();
        assertEquals(expected, cost, 1e-12);
    }

    @Test
    void testEstimateCostUsdClampsCacheCreationTokensWhenSumExceedsInput() {
        var info = registry.getModelInfo("claude-sonnet-4-5");
        assertNotNull(info);

        var clampedCreation = registry.estimateCostUsd("claude-sonnet-4-5", 1_000, 0, 600, 800);
        assertNotNull(clampedCreation);
        double expectedClamped = 600 * info.cacheReadInputTokenCost()
                + 400 * info.cacheCreationInputTokenCost();
        assertEquals(expectedClamped, clampedCreation, 1e-12);

        var clampedAllCached = registry.estimateCostUsd("claude-sonnet-4-5", 1_000, 0, 1_200, 500);
        assertNotNull(clampedAllCached);
        assertEquals(1_000 * info.cacheReadInputTokenCost(), clampedAllCached, 1e-12);
    }

    @Test
    void testEstimateCostUsdFallsBackToInputPriceWhenCacheCreationCostMissingAndNullForUnknown() {
        var gpt4o = registry.getModelInfo("gpt-4o");
        assertNotNull(gpt4o);
        assertEquals(gpt4o.inputCostPerToken(), gpt4o.cacheCreationInputTokenCost(), 1e-12);

        var withCreation = registry.estimateCostUsd("gpt-4o", 1_000, 200, 400, 300);
        var withoutCreation = registry.estimateCostUsd("gpt-4o", 1_000, 200, 400);
        assertNotNull(withCreation);
        assertNotNull(withoutCreation);
        assertEquals(withoutCreation, withCreation, 1e-12);
        assertNull(registry.estimateCostUsd("unknown-model-xyz", 1_000, 200, 100, 200));
    }

    @Test
    void testEstimateCostUsdGpt6Luna() {
        var cost = registry.estimateCostUsd("gpt-6-luna", 1_000, 200, 0);

        assertNotNull(cost);
        assertEquals(0.0002, cost, 1e-12);
    }

    @Test
    void testEstimateCostUsdGpt6LunaWithCachedTokensAndProviderPrefixes() {
        for (var model : List.of("gpt-6-luna", "openai/gpt-6-luna", "litellm/gpt-6-luna", "openai/responses/gpt-6-luna")) {
            var cost = registry.estimateCostUsd(model, 1_000, 200, 400);

            assertNotNull(cost);
            assertEquals(0.000164, cost, 1e-12, model);
        }
    }

    @Test
    void testEstimateCostUsdDeepSeekOffPeakUsesBasePrice() {
        // 2026-08-18T12:00:00Z = Beijing 20:00, off-peak
        var cost = registry.estimateCostUsd("deepseek-v4-pro", 1_000_000, 0, 0, Instant.parse("2026-08-18T12:00:00Z"));

        assertNotNull(cost);
        assertEquals(6.6e-07 * 1_000_000, cost, 1e-9);
    }

    @Test
    void testEstimateCostUsdDeepSeekPeakAppliesMultiplier() {
        // 2026-08-18T02:00:00Z = Beijing 10:00 Tuesday, peak hour
        var cost = registry.estimateCostUsd("deepseek-v4-pro", 1_000_000, 0, 0, Instant.parse("2026-08-18T02:00:00Z"));

        assertNotNull(cost);
        assertEquals(6.6e-07 * 1_000_000 * 2, cost, 1e-9);
    }

    @Test
    void testDeepSeekFlashCarriesPeakPriceWithOffPeakWindows() {
        var info = registry.getModelInfo("deepseek-flash");

        assertNotNull(info);
        assertEquals(3e-07, info.inputCostPerToken(), 1e-12);
        assertEquals(6e-09, info.cacheReadInputTokenCost(), 1e-12);
        assertEquals(1.2e-06, info.outputCostPerToken(), 1e-12);
        assertEquals(1.0, info.peakPriceMultiplier(), 1e-12);
        assertNotNull(info.offPeakPricing());
        assertEquals(1.5e-07, info.offPeakPricing().inputCostPerToken(), 1e-12);
        assertEquals(3e-09, info.offPeakPricing().cacheReadInputTokenCost(), 1e-12);
        assertEquals(6e-07, info.offPeakPricing().outputCostPerToken(), 1e-12);
    }

    @Test
    void testEstimateCostUsdDeepSeekOffPeakWindowsIncludeCachedTokensAndWeekends() {
        for (var model : List.of("deepseek-v4-pro", "deepseek/deepseek-v4-pro")) {
            for (var when : List.of("2026-08-18T00:00:00Z", "2026-08-18T04:00:00Z", "2026-08-18T10:00:00Z", "2026-08-22T02:00:00Z")) {
                var cost = registry.estimateCostUsd(model, 1_000, 200, 400, Instant.parse(when));

                assertNotNull(cost);
                assertEquals(0.0008008, cost, 1e-12, model + " at " + when);
            }
            for (var when : List.of("2026-08-18T01:00:00Z", "2026-08-18T06:00:00Z")) {
                var cost = registry.estimateCostUsd(model, 1_000, 200, 400, Instant.parse(when));

                assertNotNull(cost);
                assertEquals(0.0016016, cost, 1e-12, model + " at " + when);
            }
        }
    }

    @Test
    void testEstimateCostUsdTencentOffPeakUsesCatalogHours() {
        // tencent/deepseek-v4-pro-0813 carries its own off-peak block in the catalog
        var offPeakCost = registry.estimateCostUsd("tencent/deepseek-v4-pro-0813", 1_000, 200, 400, Instant.parse("2026-08-18T16:00:00Z"));
        var peakCost = registry.estimateCostUsd("tencent/deepseek-v4-pro-0813", 1_000, 200, 400, Instant.parse("2026-08-18T02:00:00Z"));

        assertNotNull(offPeakCost);
        assertNotNull(peakCost);
        assertEquals(0.0008008, offPeakCost, 1e-12);
        assertEquals(0.0016016, peakCost, 1e-12);
    }

    @Test
    void testIsPeakHourBoundaries() {
        assertTrue(LLMModelContextRegistry.isPeakHour(Instant.parse("2026-08-18T01:00:00Z")));   // Beijing 09:00
        assertTrue(LLMModelContextRegistry.isPeakHour(Instant.parse("2026-08-18T03:59:59Z")));   // Beijing 11:59
        assertFalse(LLMModelContextRegistry.isPeakHour(Instant.parse("2026-08-18T04:00:00Z")));  // Beijing 12:00
        assertTrue(LLMModelContextRegistry.isPeakHour(Instant.parse("2026-08-18T06:00:00Z")));   // Beijing 14:00
        assertTrue(LLMModelContextRegistry.isPeakHour(Instant.parse("2026-08-18T09:59:59Z")));   // Beijing 17:59
        assertFalse(LLMModelContextRegistry.isPeakHour(Instant.parse("2026-08-18T10:00:00Z")));  // Beijing 18:00
        assertFalse(LLMModelContextRegistry.isPeakHour(Instant.parse("2026-08-18T12:00:00Z")));  // Beijing 20:00
        assertFalse(LLMModelContextRegistry.isPeakHour(Instant.parse("2026-08-22T02:00:00Z")));  // Beijing Saturday 10:00, weekends are off-peak
        assertFalse(LLMModelContextRegistry.isPeakHour(Instant.parse("2026-08-23T06:00:00Z")));  // Beijing Sunday 14:00, weekends are off-peak
        assertTrue(LLMModelContextRegistry.isPeakHour(Instant.parse("2026-08-24T02:00:00Z")));   // Beijing Monday 10:00
    }

    @Test
    void testEstimateImageCostUsdGptImage2TokenDetails() {
        // azure/gpt-image-2: input_cost_per_token=5e-6, input_cost_per_image_token=8e-6, output_cost_per_image_token=3e-5
        var cost = registry.estimateImageCostUsd("gpt-image-2", 100, 50, 200, 1);

        assertNotNull(cost);
        assertEquals(100 * 5e-6 + 50 * 8e-6 + 200 * 3e-5, cost, 1e-12);
    }

    @Test
    void testEstimateImageCostGptImage2RecordsTokenUnits() {
        var estimate = registry.estimateImageCost("azure/gpt-image-2", 100, 50, 200, 1);

        assertNotNull(estimate);
        assertEquals("azure/gpt-image-2", estimate.pricingModelId());
        assertEquals(200.0, estimate.units());
        assertEquals("token", estimate.unitType());
    }

    @Test
    void testEstimateImageCostGptImage25DeploymentPricedByTokens() {
        // azure gpt-image-2.5 deployments are their own catalog keys: text 5e-6/token, image input 8e-6/token,
        // image output 3e-5/token — the token path prices the real usage the response reports
        var estimate = registry.estimateImageCost("gpt-image-2.5-flare", 100, 1_024, 3_100, 1);

        assertNotNull(estimate);
        assertEquals("gpt-image-2.5-flare", estimate.pricingModelId());
        assertEquals(100 * 5e-6 + 1_024 * 8e-6 + 3_100 * 3e-5, estimate.costUsd(), 1e-12);
        assertEquals(3_100.0, estimate.units());
        assertEquals("token", estimate.unitType());
    }

    @Test
    void testEstimateImageCostGptImage25DeploymentVariants() {
        assertNotNull(registry.estimateImageCostUsd("gpt-image-2.5-sunburst", 100, null, 196, 1));
        assertNotNull(registry.estimateImageCostUsd("gpt-image-2.5-flare-2026-09-08", 100, null, 196, 1));
        assertNotNull(registry.estimateImageCostUsd("gpt-image-2.5-sunburst-2026-09-08", 100, null, 196, 1));
    }

    @Test
    void testEstimateImageCostFallsBackToPerImage() {
        // aiml/dall-e-3 has no image-token prices but output_cost_per_image=0.052
        var cost = registry.estimateImageCostUsd("aiml/dall-e-3", null, null, null, 2);

        assertNotNull(cost);
        assertEquals(0.104, cost, 1e-12);
    }

    @Test
    void testEstimateImageCostUnknownModelReturnsNull() {
        assertNull(registry.estimateImageCostUsd("no-such-image-model", 100, 50, 200, 1));
        assertNull(registry.estimateImageCostUsd("gpt-image-2", null, null, null, 0));
    }

    @Test
    void testEstimateVideoCostVeoPreviewKey() {
        var cost = registry.estimateVideoCostUsd("gemini/veo-3.1-generate-preview", 8, null, null, null);

        assertNotNull(cost);
        assertEquals(3.2, cost, 1e-12);
    }

    @Test
    void testEstimateVideoCostVertexGaIdMapsToCatalogKey() {
        // Vertex GA id veo-3.1-generate-001 must resolve to the catalog key gemini/veo-3.1-generate-001 (0.4/s)
        var estimate = registry.estimateVideoCost("veo-3.1-generate-001", 8, null, null, null);

        assertNotNull(estimate);
        assertEquals("gemini/veo-3.1-generate-001", estimate.pricingModelId());
        assertEquals(3.2, estimate.costUsd(), 1e-12);
        assertEquals(8.0, estimate.units());
        assertEquals("second", estimate.unitType());
    }

    @Test
    void testEstimateVideoCostGeminiOmniPricesVideoOutputTokens() {
        // gemini omni (mode=chat): input 1.5e-6/token, text output 9e-6/token, video output 1.75e-5/token.
        // Duration is unknown on the Interactions API, so the token path must win over any per-second price.
        var cost = registry.estimateVideoCostUsd("gemini-omni-flash-preview", null, 5_000, 28_832, 28_832);

        assertNotNull(cost);
        assertEquals(5_000 * 1.5e-6 + 28_832 * 1.75e-5, cost, 1e-12);
    }

    @Test
    void testEstimateVideoCostGeminiOmniSplitsTextAndVideoOutputTokens() {
        var estimate = registry.estimateVideoCost("gemini-omni-flash-preview", null, 1_000, 3_000, 2_000);

        assertNotNull(estimate);
        assertEquals(1_000 * 1.5e-6 + 2_000 * 1.75e-5 + 1_000 * 9e-6, estimate.costUsd(), 1e-12);
        assertEquals(2_000.0, estimate.units());
        assertEquals("video_token", estimate.unitType());
    }

    @Test
    void testEstimateVideoCostIgnoresChatModelPerSecondPrice() {
        // bedrock commitment chat models carry a compute output_cost_per_second that must not be used as media pricing
        assertNull(registry.estimateVideoCostUsd("bedrock/*/1-month-commitment/cohere.command-light-text-v14", 8, null, null, null));
    }

    @Test
    void testEstimateVideoCostUnknownModelOrMissingSecondsReturnsNull() {
        assertNull(registry.estimateVideoCostUsd("no-such-video-model", 8, null, null, null));
        assertNull(registry.estimateVideoCostUsd("gemini/veo-3.1-generate-preview", null, null, null, null));
    }
}
