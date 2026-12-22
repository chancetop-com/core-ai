package ai.core.agent.guard;

import ai.core.agent.ExecutionContext;
import ai.core.utils.JsonUtil;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.TextNode;

import java.io.IOException;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * @author Lim Chen
 */
final class GraderEvidenceRedactor {
    private static final String MASK = "[redacted]";
    private static final Pattern NUMBER = Pattern.compile("-?\\d+(?:\\.\\d+)?(?:[eE][+-]?\\d+)?");
    private static final Pattern UNICODE_ESCAPE = Pattern.compile("\\\\+u([0-9A-Fa-f]{4})");
    private static final Set<String> LITERALS = Set.of("true", "false", "null");

    private static boolean isDocument(String text) {
        if (text.startsWith("{") || text.startsWith("[") || text.startsWith("\"")) return true;
        var scalar = text.stripTrailing();
        return LITERALS.contains(scalar) || NUMBER.matcher(scalar).matches();
    }

    private static BigDecimal number(String text) {
        if (!NUMBER.matcher(text).matches()) return null;
        try {
            return new BigDecimal(text).stripTrailingZeros();
        } catch (NumberFormatException | ArithmeticException e) {
            return null;
        }
    }

    private final Set<String> fields = new HashSet<>(Set.of("runtime_variables", "runtimeVariables", "reasoning_content",
        "reasoningContent", "chain_of_thought", "run_nonce"));
    private final List<String> values = new ArrayList<>();
    private final Set<BigDecimal> numbers = new HashSet<>();

    GraderEvidenceRedactor(ExecutionContext context) {
        if (context == null) return;
        context.getCustomVariables().forEach((name, value) -> {
            if (name.startsWith(ExecutionContext.INTERNAL_VARIABLE_PREFIX) || !(value instanceof String text) || text.isBlank()) return;
            fields.add(name);
            values.add(text);
            var numeric = number(text);
            if (numeric != null) numbers.add(numeric);
            var encoded = JsonUtil.toJson(text);
            if (encoded.length() > text.length() + 2) values.add(encoded.substring(1, encoded.length() - 1));
        });
        values.sort(Comparator.comparingInt(String::length).reversed());
    }

    ToolEvidenceRecord redact(ToolEvidenceRecord call) {
        var raw = call.rawResult();
        if (raw == null) return call;
        var text = raw.stripLeading();
        if (!text.startsWith("{") && !text.startsWith("[")) return copy(call, redactText(raw), call.failed());
        if (!mayContainValue(text) && fields.stream().noneMatch(text::contains)) return call;
        try {
            return copy(call, cleanDocument(text, true), call.failed());
        } catch (IOException e) {
            return copy(call, MASK, true);
        }
    }

    String redactText(String input) {
        if (input == null || values.isEmpty()) return input;
        var text = input.stripLeading();
        if (!mayContainValue(text)) return input;
        if (!isDocument(text)) return mask(input);
        try {
            return cleanDocument(text, false);
        } catch (IOException e) {
            return mask(input);
        }
    }

    private boolean mayContainValue(String text) {
        return !numbers.isEmpty() || text.contains("\\") || values.stream().anyMatch(text::contains);
    }

    private String cleanDocument(String text, boolean excludeFields) throws IOException {
        var node = JsonUtil.OBJECT_MAPPER.reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS,
            DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS).readTree(text);
        return JsonUtil.toJson(clean(node, excludeFields));
    }

    private JsonNode clean(JsonNode node, boolean excludeFields) {
        if (node.isTextual()) return TextNode.valueOf(mask(node.textValue()));
        if (node.isNumber() && !numbers.isEmpty() && numbers.contains(node.decimalValue().stripTrailingZeros())) return TextNode.valueOf(MASK);
        if ((node.isBoolean() || node.isNull()) && values.contains(node.asText())) return TextNode.valueOf(MASK);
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
        var masked = maskValues(input);
        if (values.isEmpty() || !masked.contains("\\")) return masked;
        var decoded = UNICODE_ESCAPE.matcher(masked).replaceAll(match ->
            Matcher.quoteReplacement(Character.toString(Integer.parseInt(match.group(1), 16)))).replace("\\/", "/");
        if (decoded.equals(masked)) return masked;
        var safe = maskValues(decoded);
        return decoded.equals(safe) ? masked : safe;
    }

    private String maskValues(String input) {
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
