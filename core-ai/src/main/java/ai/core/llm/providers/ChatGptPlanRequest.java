package ai.core.llm.providers;

import ai.core.llm.domain.CompletionRequest;
import core.framework.util.Strings;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The Responses request a ChatGPT plan accepts: nothing is stored, sampling and output limits are
 * not configurable, and function tools have to be grouped in a namespace.
 * See https://developers.openai.com/siwc/token-sharing-open-source/preview-limitations
 *
 * @author xander
 */
final class ChatGptPlanRequest {
    private static final String TOOL_NAMESPACE = "core_ai";
    private static final List<String> UNSUPPORTED_FIELDS = List.of("temperature", "top_p", "max_output_tokens");

    /**
     * @param extraBody the connection's extra request fields. Only its thinking level applies here: the
     *                  rest is written for chat completions, and the plan rejects fields it does not know.
     */
    @SuppressWarnings("unchecked")
    static Map<String, Object> body(CompletionRequest request, Object extraBody, ReasoningReplay replay) {
        var body = LiteLLMResponsesRequestMapper.toResponsesBody(request);
        UNSUPPORTED_FIELDS.forEach(body::remove);
        body.put("store", Boolean.FALSE);
        body.put("reasoning", reasoning(body.get("reasoning"), extraBody));
        if (!Strings.isBlank(request.getSessionId())) {
            body.put("prompt_cache_key", request.getSessionId());
        }
        var input = replay.insertInto((List<Map<String, Object>>) body.get("input"), request.model);
        for (var item : input) {
            if ("function_call".equals(item.get("type"))) item.put("namespace", TOOL_NAMESPACE);
            else if ("system".equals(item.get("role"))) item.put("role", "developer");
        }
        body.put("input", input);
        if (body.get("tools") instanceof List<?> tools) {
            var namespace = new LinkedHashMap<String, Object>();
            namespace.put("type", "namespace");
            namespace.put("name", TOOL_NAMESPACE);
            namespace.put("description", "Tools available in this session.");
            namespace.put("tools", tools);
            body.put("tools", List.of(namespace));
        }
        return body;
    }

    private static Map<String, Object> reasoning(Object requested, Object extraBody) {
        var reasoning = new LinkedHashMap<String, Object>();
        if (requested instanceof Map<?, ?> map) {
            reasoning.putAll(LiteLLMResponsesUtil.asStringObjectMap(map));
        } else if (extraBody instanceof Map<?, ?> extra && extra.get("reasoning_effort") instanceof String effort) {
            reasoning.put("effort", effort);
        }
        reasoning.put("summary", "auto");
        return reasoning;
    }

    private ChatGptPlanRequest() {
    }
}
