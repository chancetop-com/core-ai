package ai.core.llm;

import ai.core.llm.providers.MockLLMProvider;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * @author stephen
 */
class LLMProvidersTest {
    private static LLMProvider mockProvider(String model) {
        return new MockLLMProvider(new LLMProviderConfig(model, 0.7d, null));
    }

    @Test
    void supportsMultipleConnectionsSharingSameTypeWithCompatibleLookup() {
        var providers = new LLMProviders();
        var openaiDirect = mockProvider("gpt-4o");
        var minimax = mockProvider("MiniMax-M4");
        var custom = mockProvider("qwen-max");

        providers.addProvider("openai", LLMProviderType.OPENAI, openaiDirect);
        providers.addProvider("minimax", LLMProviderType.OPENAI, minimax);
        providers.addProvider("custom", LLMProviderType.OPENAI, custom);

        assertSame(openaiDirect, providers.getProviderById("openai"));
        assertSame(minimax, providers.getProviderById("minimax"));
        assertSame(custom, providers.getProviderById("custom"));
        assertEquals("minimax", providers.getProviderId(minimax));
        assertSame(openaiDirect, providers.getProvider(LLMProviderType.OPENAI));
    }

    @Test
    void getProviderByTypeFallsBackToLastRegisteredWhenNoMatchingIdExists() {
        var providers = new LLMProviders();
        var first = mockProvider("m1");
        var second = mockProvider("m2");

        providers.addProvider("minimax", LLMProviderType.OPENAI, first);
        providers.addProvider("vllm", LLMProviderType.OPENAI, second);

        assertSame(second, providers.getProvider(LLMProviderType.OPENAI));
        assertSame(first, providers.getProviderById("minimax"));
        assertSame(second, providers.getProviderById("vllm"));
    }

    @Test
    void defaultProviderIdTakesPrecedenceOverDefaultType() {
        var providers = new LLMProviders();
        var server = mockProvider("claude-sonnet-4");
        var minimax = mockProvider("MiniMax-M4");
        var deepseek = mockProvider("deepseek-chat");

        providers.addProvider("server", LLMProviderType.LITELLM, server);
        providers.addProvider("deepseek", LLMProviderType.DEEPSEEK, deepseek);
        providers.addProvider("minimax", null, minimax);

        providers.setDefaultProvider(LLMProviderType.DEEPSEEK);
        assertSame(deepseek, providers.getDefaultProvider());
        assertSame(deepseek, providers.getProvider());

        providers.setDefaultProviderId("minimax");
        assertEquals("minimax", providers.getDefaultProviderId());
        assertSame(minimax, providers.getDefaultProvider());
        assertSame(minimax, providers.getProvider());
        assertFalse(providers.isEmpty());
    }

    @Test
    void serverAndLitellmAliasesResolveEachOtherWithoutDuplicatingIds() {
        var providers = new LLMProviders();
        var server = mockProvider("claude-sonnet-4");

        providers.addProvider(LLMProviderType.LITELLM, server);
        providers.addProvider("server", LLMProviderType.LITELLM, server);

        assertSame(server, providers.getProviderById("server"));
        assertSame(server, providers.getProviderById("litellm"));
        assertSame(server, providers.getProvider(LLMProviderType.LITELLM));
        assertEquals("server", providers.getProviderId(server));
        assertEquals(1, providers.getProviderIds().size());
    }

    @Test
    void setReasoningEffortInjectsAndClearsExtraBodyWithoutMutatingBase() {
        var config = new LLMProviderConfig("MiniMax-M4", 0.7d, null);
        config.setReasoningEffort("high");
        @SuppressWarnings("unchecked")
        var map = (Map<String, Object>) config.getRequestExtraBody();
        assertEquals("high", map.get("reasoning_effort"));

        config.setReasoningEffort(null);
        @SuppressWarnings("unchecked")
        var cleared = (Map<String, Object>) config.getRequestExtraBody();
        assertTrue(cleared.isEmpty());

        var fresh = new LLMProviderConfig("MiniMax-M4", 0.7d, null);
        fresh.setRequestExtraBody("{\"top_p\":0.9}");
        fresh.setReasoningEffort("xhigh");
        @SuppressWarnings("unchecked")
        var merged = (Map<String, Object>) fresh.getRequestExtraBody();
        assertEquals(0.9, merged.get("top_p"));
        assertEquals("xhigh", merged.get("reasoning_effort"));
        assertNull(new LLMProviders().getProviderById("missing"));
    }
}
