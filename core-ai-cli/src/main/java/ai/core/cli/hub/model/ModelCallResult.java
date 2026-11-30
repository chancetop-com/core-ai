package ai.core.cli.hub.model;

import ai.core.cli.hub.HubCliError;
import ai.core.cli.hub.HubExitCodes;
import ai.core.utils.JsonUtil;
import com.fasterxml.jackson.core.JsonProcessingException;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The part of a chat.completions response a {@code model call} caller needs: the first choice's text,
 * finish reason and token usage, plus — for structured output — the parsed JSON value or the reason
 * it could not be parsed.
 *
 * @author stephen
 */
record ModelCallResult(String model, String content, String finishReason, Long inputTokens, Long outputTokens,
                       boolean structured, Object output, String outputError) {

    static ModelCallResult from(Map<String, Object> response, String requestedModel, boolean structured) {
        if (!(response.get("choices") instanceof List<?> choices) || choices.isEmpty()
                || !(choices.getFirst() instanceof Map<?, ?> choice)) {
            throw new HubCliError(HubExitCodes.TOOL_ERROR, "model returned no choices");
        }
        var message = choice.get("message") instanceof Map<?, ?> map ? map : Map.of();
        String content = text(message.get("content"));
        if (content == null && message.get("refusal") instanceof String refusal) content = refusal;
        String model = response.get("model") instanceof String value && !value.isBlank() ? value : requestedModel;
        String finishReason = choice.get("finish_reason") instanceof String value ? value : null;
        var usage = response.get("usage") instanceof Map<?, ?> map ? map : Map.of();
        Long inputTokens = number(usage.get("prompt_tokens"));
        Long outputTokens = number(usage.get("completion_tokens"));
        if (!structured) return new ModelCallResult(model, content, finishReason, inputTokens, outputTokens, false, null, null);
        if (content == null || content.isBlank()) {
            return new ModelCallResult(model, content, finishReason, inputTokens, outputTokens, true, null, "model returned empty output");
        }
        try {
            Object output = parseJson(content);
            return new ModelCallResult(model, content, finishReason, inputTokens, outputTokens, true, output, null);
        } catch (JsonProcessingException e) {
            return new ModelCallResult(model, content, finishReason, inputTokens, outputTokens, true, null,
                    "model output is not valid JSON: " + e.getOriginalMessage());
        }
    }

    static Object parseJson(String content) throws JsonProcessingException {
        String text = content.strip();
        if (text.startsWith("```")) {
            int firstLineEnd = text.indexOf('\n');
            int fenceEnd = text.lastIndexOf("```");
            if (firstLineEnd > 0 && fenceEnd > firstLineEnd) text = text.substring(firstLineEnd + 1, fenceEnd).strip();
        }
        return JsonUtil.OBJECT_MAPPER.readValue(text, Object.class);
    }

    private static String text(Object content) {
        if (content instanceof String value) return value;
        if (!(content instanceof List<?> parts)) return null;
        var builder = new StringBuilder();
        for (var part : parts) {
            if (part instanceof Map<?, ?> map && map.get("text") instanceof String value) builder.append(value);
        }
        return builder.isEmpty() ? null : builder.toString();
    }

    private static Long number(Object value) {
        return value instanceof Number number ? number.longValue() : null;
    }

    boolean failed() {
        return structured && outputError != null;
    }

    Map<String, Object> toJson() {
        var result = new LinkedHashMap<String, Object>();
        result.put("model", model);
        result.put("content", content);
        if (structured) {
            result.put("output", output);
            if (outputError != null) result.put("output_error", outputError);
        }
        result.put("finish_reason", finishReason);
        var usage = new LinkedHashMap<String, Object>();
        usage.put("input", inputTokens);
        usage.put("output", outputTokens);
        result.put("token_usage", usage);
        return result;
    }
}
