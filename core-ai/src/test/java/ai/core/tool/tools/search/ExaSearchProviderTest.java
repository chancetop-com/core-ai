package ai.core.tool.tools.search;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ExaSearchProviderTest {
    private static final String RATE_LIMITED = """
            event: message
            data: {"result":{"content":[{"type":"text","text":"You've hit Exa's free MCP rate limit. Sign in to a free Exa account for dedicated rate limits."}]},"jsonrpc":"2.0","id":1}
            """;

    @Test
    void returnsTheSearchText() {
        var results = ExaSearchProvider.parseResponse("""
                event: message
                data: {"result":{"content":[{"type":"text","text":"Title: Jianbing"}]},"jsonrpc":"2.0","id":1}
                """);

        assertEquals("Title: Jianbing", results.getFirst().snippet());
    }

    @Test
    void failsOnARateLimitNoticeSentAsAResult() {
        var error = assertThrows(IllegalStateException.class, () -> ExaSearchProvider.parseResponse(RATE_LIMITED));

        assertTrue(error.getMessage().contains("rate limit"), error.getMessage());
    }

    @Test
    void failsOnAToolErrorSentAsAResult() {
        assertThrows(IllegalStateException.class, () -> ExaSearchProvider.parseResponse(
                "{\"result\":{\"isError\":true,\"content\":[{\"type\":\"text\",\"text\":\"upstream timeout\"}]}}"));
    }

    @Test
    void keepsAPageThatOnlyMentionsRateLimits() {
        var results = ExaSearchProvider.parseResponse(
                "{\"result\":{\"content\":[{\"type\":\"text\",\"text\":\"Title: Exa pricing, free MCP rate limit explained\"}]}}");

        assertEquals(1, results.size());
    }

    @Test
    void rateLimitFallsBackToTheNextProvider() {
        SearchProvider exa = (query, allowed, blocked, max) -> ExaSearchProvider.parseResponse(RATE_LIMITED);
        SearchProvider bing = (query, allowed, blocked, max) -> List.of(new SearchResult("Jianbing", "https://example.com", "crepe"));

        var results = new FallbackSearchProvider(List.of(exa, bing)).search("jianbing", null, null, 10);

        assertEquals("https://example.com", results.getFirst().url());
    }
}
