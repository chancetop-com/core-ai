package ai.core.agent.guard;

import ai.core.agent.ExecutionContext;
import ai.core.utils.JsonUtil;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.TextNode;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * @author Lim Chen
 */
final class GraderEvidenceRedactor {
    private static final String MASK = "[redacted]";
    private final Set<String> fields = new HashSet<>(Set.of("runtime_variables", "runtimeVariables", "reasoning_content",
        "reasoningContent", "chain_of_thought", "run_nonce"));
    private final List<String> values = new ArrayList<>();

    GraderEvidenceRedactor(ExecutionContext context) {
        if (context == null) return;
        context.getCustomVariables().forEach((name, value) -> {
            if (name.startsWith(ExecutionContext.INTERNAL_VARIABLE_PREFIX) || !(value instanceof String text) || text.isBlank()) return;
            fields.add(name);
            values.add(text);
            var encoded = JsonUtil.toJson(text);
            if (encoded.length() > text.length() + 2) values.add(encoded.substring(1, encoded.length() - 1));
        });
        values.sort(Comparator.comparingInt(String::length).reversed());
    }

    ToolEvidenceRecord redact(ToolEvidenceRecord call) {
        var raw = call.rawResult();
        if (raw == null) return call;
        var text = raw.stripLeading();
        if (!text.startsWith("{") && !text.startsWith("[")) return copy(call, mask(raw), call.failed());
        if (!text.contains("\\") && fields.stream().noneMatch(text::contains) && values.stream().noneMatch(text::contains)) return call;
        try {
            return copy(call, JsonUtil.toJson(clean(parse(text), true)), call.failed());
        } catch (IOException e) {
            return copy(call, MASK, true);
        }
    }

    String redactText(String input) {
        if (input == null || values.isEmpty()) return input;
        var text = input.stripLeading();
        if (!text.startsWith("{") && !text.startsWith("[")) return mask(input);
        if (!text.contains("\\") && values.stream().noneMatch(text::contains)) return input;
        try {
            var node = parse(text);
            var cleaned = clean(node, false);
            return node.equals(cleaned) ? input : JsonUtil.toJson(cleaned);
        } catch (IOException e) {
            return mask(input);
        }
    }

    private JsonNode parse(String text) throws IOException {
        return JsonUtil.OBJECT_MAPPER.reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS,
            DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS).readTree(text);
    }

    private JsonNode clean(JsonNode node, boolean excludeFields) {
        if (node.isTextual()) return TextNode.valueOf(mask(node.textValue()));
        if (node.isArray()) {
            var array = JsonUtil.OBJECT_MAPPER.createArrayNode();
            for (var child : node) array.add(clean(child, excludeFields));
            return array;
        }
        if (node.isObject()) {
            var clean = JsonUtil.OBJECT_MAPPER.createObjectNode();
            node.properties().forEach(entry -> {
                if (!excludeFields || !fields.contains(entry.getKey())) clean.set(mask(entry.getKey()), clean(entry.getValue(), excludeFields));
            });
            return clean;
        }
        return node;
    }

    private String mask(String input) {
        var result = input;
        for (var secret : values) {
            if (!result.contains(secret)) continue;
            if (secret.length() < 4) {
                result = result.replaceAll("(?<![\\p{L}\\p{N}])" + Pattern.quote(secret) + "(?![\\p{L}\\p{N}])", MASK);
            } else {
                result = result.replace(secret, MASK);
            }
        }
        return result;
    }

    private ToolEvidenceRecord copy(ToolEvidenceRecord call, String text, boolean failed) {
        if (text.equals(call.rawResult()) && failed == call.failed()) return call;
        return new ToolEvidenceRecord(call.turnIndex(), call.toolCallId(), call.toolName(), call.argsSummary(), text, failed);
    }
}
