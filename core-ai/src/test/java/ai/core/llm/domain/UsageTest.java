package ai.core.llm.domain;

import ai.core.utils.JsonUtil;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Verifies prompt cache creation token parsing and aggregation on {@link Usage}.
 *
 * @author stephen
 */
class UsageTest {

    @Test
    void parsesTopLevelAndNestedCacheCreationTokensWithoutDoubleCounting() {
        var topLevel = JsonUtil.fromJson(Usage.class,
                "{\"prompt_tokens\":100,\"completion_tokens\":20,\"total_tokens\":120,"
                        + "\"cache_creation_input_tokens\":60}");
        var nested = JsonUtil.fromJson(Usage.class,
                "{\"prompt_tokens\":100,\"completion_tokens\":20,\"total_tokens\":120,"
                        + "\"prompt_tokens_details\":{\"cached_tokens\":10,\"cache_creation_tokens\":60}}");
        var duplicated = JsonUtil.fromJson(Usage.class,
                "{\"prompt_tokens\":100,\"completion_tokens\":20,\"total_tokens\":120,"
                        + "\"cache_creation_input_tokens\":60,"
                        + "\"prompt_tokens_details\":{\"cached_tokens\":10,\"cache_creation_tokens\":60}}");

        assertEquals(60, topLevel.getCacheCreationTokens());
        assertEquals(60, nested.getCacheCreationTokens());
        assertEquals(60, duplicated.getCacheCreationTokens());
    }

    @Test
    void addAndSubtractAggregateBothCacheCreationFields() {
        var total = new Usage(100, 20, 120);
        total.setCacheCreationInputTokens(40);
        var details1 = new Usage.PromptTokensDetails();
        details1.cachedTokens = 10;
        details1.cacheCreationTokens = 25;
        total.setPromptTokensDetails(details1);

        var delta = new Usage(50, 10, 60);
        delta.setCacheCreationInputTokens(15);
        var details2 = new Usage.PromptTokensDetails();
        details2.cachedTokens = 5;
        details2.cacheCreationTokens = 12;
        delta.setPromptTokensDetails(details2);

        total.add(delta);
        assertEquals(55, total.getCacheCreationInputTokens());
        assertEquals(55, total.getCacheCreationTokens());
        assertEquals(37, total.getPromptTokensDetails().cacheCreationTokens);
        assertEquals(15, total.getPromptTokensDetails().cachedTokens);
        assertTrue(total.toString().contains("cacheCreationTokens=55"));

        total.subtract(delta);
        assertEquals(40, total.getCacheCreationInputTokens());
        assertEquals(25, total.getPromptTokensDetails().cacheCreationTokens);
        assertEquals(10, total.getPromptTokensDetails().cachedTokens);

        var zero = new Usage(10, 5, 15);
        assertEquals(0, zero.getCacheCreationTokens());
        assertFalse(zero.toString().contains("cacheCreationTokens"));
    }
}
