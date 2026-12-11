package ai.core.llm.providers;

import java.util.List;
import java.util.Map;

/**
 * Extracts the upstream request id from provider response headers. Providers disagree on the header
 * name (OpenAI and DeepSeek use x-request-id, Azure adds apim-request-id, Anthropic uses request-id)
 * and a relay may forward none of them, so the lookup is best-effort and ordered by how commonly the
 * value is the one a provider's support team asks for.
 *
 * @author stephen
 */
public final class ProviderRequestIds {
    private static final List<String> HEADER_NAMES = List.of(
            "x-request-id",
            "request-id",
            "apim-request-id",
            "x-ms-request-id",
            "x-deepseek-request-id");

    public static String fromHeaders(Map<String, String> headers) {
        if (headers == null || headers.isEmpty()) return null;
        for (var name : HEADER_NAMES) {
            var value = headers.get(name);
            if (value != null && !value.isBlank()) return value.trim();
        }
        return null;
    }

    private ProviderRequestIds() {
    }
}
