package ai.core.tool.tools.search;

import core.framework.json.JSON;
import core.framework.util.Strings;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Exa AI search provider via MCP endpoint (free, no API key required).
 * Returns full page content optimized for LLM consumption.
 *
 * @author stephen
 */
public class ExaSearchProvider implements SearchProvider {
    private static final Logger LOGGER = LoggerFactory.getLogger(ExaSearchProvider.class);
    private static final String EXA_MCP_URL = "https://mcp.exa.ai/mcp";
    private static final int CONTEXT_MAX_CHARACTERS = 10000;
    private static final String RATE_LIMIT_NOTICE = "You've hit Exa's free MCP rate limit";

    @SuppressWarnings("unchecked")
    static List<SearchResult> parseResponse(String responseText) {
        // response may be SSE (data: {...}) or plain JSON
        String jsonText = responseText;
        for (String line : responseText.split("\n")) {
            if (line.startsWith("data: ")) {
                jsonText = line.substring(6).trim();
                break;
            }
        }

        Map<String, Object> data = JSON.fromJSON(Map.class, jsonText);
        var result = (Map<String, Object>) data.get("result");
        if (result == null) return List.of();

        var content = (List<Map<String, Object>>) result.get("content");
        if (content == null || content.isEmpty()) return List.of();

        var text = (String) content.get(0).get("text");
        if (Strings.isBlank(text)) return List.of();
        // Exa also reports failures as an ordinary 200 result; failing here lets the next provider answer
        if (Boolean.TRUE.equals(result.get("isError")) || text.startsWith(RATE_LIMIT_NOTICE)) {
            throw new IllegalStateException("Exa MCP search failed: " + text);
        }

        // MCP returns pre-formatted full-page content as a single text block
        return List.of(new SearchResult("", "", text));
    }

    private final HttpClient client = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(30))
            .build();

    @Override
    public List<SearchResult> search(String query, List<String> allowedDomains, List<String> blockedDomains, int maxResults) {
        LOGGER.debug("Exa MCP search: {}", query);

        var arguments = new HashMap<String, Object>();
        arguments.put("query", query);
        arguments.put("numResults", maxResults);
        arguments.put("livecrawl", "fallback");
        arguments.put("contextMaxCharacters", CONTEXT_MAX_CHARACTERS);
        if (allowedDomains != null && !allowedDomains.isEmpty()) arguments.put("includeDomains", allowedDomains);
        if (blockedDomains != null && !blockedDomains.isEmpty()) arguments.put("excludeDomains", blockedDomains);

        var body = Map.of(
                "jsonrpc", "2.0",
                "id", 1,
                "method", "tools/call",
                "params", Map.of("name", "web_search_exa", "arguments", arguments)
        );

        var request = HttpRequest.newBuilder()
                .uri(URI.create(EXA_MCP_URL))
                .header("Content-Type", "application/json")
                .header("Accept", "application/json, text/event-stream")
                .timeout(Duration.ofSeconds(60))
                .POST(HttpRequest.BodyPublishers.ofString(JSON.toJSON(body), StandardCharsets.UTF_8))
                .build();

        HttpResponse<String> response;
        try {
            response = client.send(request, HttpResponse.BodyHandlers.ofString());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new RuntimeException("Exa MCP search request interrupted", e);
        } catch (IOException e) {
            throw new RuntimeException("Exa MCP search request failed: " + e.getMessage(), e);
        }
        if (response.statusCode() >= 400) {
            throw new IllegalStateException("Exa MCP search failed, statusCode=" + response.statusCode());
        }
        return parseResponse(response.body());
    }
}
