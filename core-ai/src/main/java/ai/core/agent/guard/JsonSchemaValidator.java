package ai.core.agent.guard;

import ai.core.utils.JsonUtil;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectReader;
import com.fasterxml.jackson.databind.node.DecimalNode;

import java.io.IOException;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * @author Lim Chen
 */
public final class JsonSchemaValidator {
    private static final int MAX_DEPTH = 64;
    private static final int MAX_ERRORS = 32;
    private static final ObjectReader READER = JsonUtil.OBJECT_MAPPER.reader()
        .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS, DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY,
            DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS);
    private static final Pattern IDENTIFIER = Pattern.compile("[a-zA-Z_$][a-zA-Z0-9_$]*");

    private static boolean matchesType(JsonNode type, JsonNode value) {
        if (type.isArray()) {
            for (var member : type) {
                if (member.isTextual() && matchesType(member, value)) return true;
            }
            return false;
        }
        return switch (type.asText()) {
            case "null" -> value.isNull();
            case "boolean" -> value.isBoolean();
            case "object" -> value.isObject();
            case "array" -> value.isArray();
            case "string" -> value.isTextual();
            case "number" -> value.isNumber();
            case "integer" -> value.isNumber() && value.decimalValue().stripTrailingZeros().scale() <= 0;
            default -> false;
        };
    }

    private static JsonNode comparable(JsonNode value) {
        if (value.isNumber()) return DecimalNode.valueOf(value.decimalValue());
        if (value.isArray()) {
            var array = JsonUtil.OBJECT_MAPPER.createArrayNode();
            for (var child : value) array.add(comparable(child));
            return array;
        }
        if (value.isObject()) {
            var object = JsonUtil.OBJECT_MAPPER.createObjectNode();
            value.properties().forEach(entry -> object.set(entry.getKey(), comparable(entry.getValue())));
            return object;
        }
        return value;
    }

    private static boolean allowed(JsonNode choices, JsonNode value) {
        var actual = comparable(value);
        for (var choice : choices) {
            if (actual.equals(comparable(choice))) return true;
        }
        return false;
    }

    private static String fieldPath(String path, String field) {
        if (IDENTIFIER.matcher(field).matches()) return path + "." + field;
        return path + "[" + JsonUtil.toJson(field) + "]";
    }

    private static String stripFence(String candidate) {
        var text = candidate.strip();
        if (!text.startsWith("```") || !text.endsWith("```")) return text;
        int newline = text.indexOf('\n');
        if (newline < 0 || newline >= text.length() - 3) return text;
        var language = text.substring(3, newline).strip();
        if (!language.isEmpty() && !"json".equalsIgnoreCase(language)) return text;
        return text.substring(newline + 1, text.length() - 3).strip();
    }

    private final JsonNode root;

    public JsonSchemaValidator(String schema) {
        try {
            root = READER.readTree(schema);
        } catch (IOException e) {
            throw new IllegalArgumentException("Invalid JSON schema", e);
        }
        if (!root.isObject()) throw new IllegalArgumentException("Expected a JSON schema object");
    }

    public Result validate(String candidate) {
        return validate(candidate, false);
    }

    public Result validate(String candidate, boolean allowFence) {
        if (candidate == null || candidate.isBlank()) return Result.invalid("$: empty JSON");
        try {
            var value = READER.readTree(allowFence ? stripFence(candidate) : candidate);
            if (value.isMissingNode()) return Result.invalid("$: empty JSON");
            var errors = new ArrayList<String>();
            check(root, value, "$", 0, errors);
            return new Result(errors.isEmpty() ? JsonUtil.toJson(value) : null, errors);
        } catch (IOException e) {
            return Result.invalid("$: invalid JSON");
        } catch (PatternSyntaxException e) {
            return Result.invalid("$: invalid schema pattern");
        }
    }

    private void check(JsonNode schema, JsonNode value, String path, int depth, List<String> errors) {
        if (errors.size() >= MAX_ERRORS) return;
        if (depth > MAX_DEPTH) {
            errors.add(path + ": schema depth limit exceeded");
            return;
        }
        if (!schema.isObject()) {
            if (!schema.isBoolean() || !schema.booleanValue()) errors.add(path + ": not permitted by schema");
            return;
        }
        if (schema.has("$ref")) {
            var ref = schema.get("$ref").asText();
            if (!"#".equals(ref) && !ref.startsWith("#/")) {
                errors.add(path + ": expected a local schema reference");
                return;
            }
            var resolved = root.at(ref.substring(1));
            if (resolved.isMissingNode()) {
                errors.add(path + ": unresolved schema reference");
                return;
            }
            check(resolved, value, path, depth + 1, errors);
        }
        if (schema.has("type") && !matchesType(schema.get("type"), value)) {
            errors.add(path + ": expected " + schema.get("type"));
            return;
        }
        if (schema.has("enum") && !allowed(schema.get("enum"), value)) errors.add(path + ": value outside enum");
        if (value.isObject()) checkObject(schema, value, path, depth, errors);
        if (value.isArray()) checkArray(schema, value, path, depth, errors);
        if (value.isTextual()) checkString(schema, value.textValue(), path, errors);
        if (value.isNumber()) checkNumber(schema, value.decimalValue(), path, errors);
    }

    private void checkObject(JsonNode schema, JsonNode value, String path, int depth, List<String> errors) {
        for (var required : schema.path("required")) {
            if (errors.size() >= MAX_ERRORS) return;
            if (!value.has(required.asText())) errors.add(fieldPath(path, required.asText()) + ": required");
        }
        for (var field : value.properties()) {
            if (errors.size() >= MAX_ERRORS) return;
            var name = field.getKey();
            var child = fieldPath(path, name);
            var property = schema.path("properties").get(name);
            boolean matched = property != null;
            if (matched) check(property, field.getValue(), child, depth + 1, errors);
            for (var entry : schema.path("patternProperties").properties()) {
                if (Pattern.compile(entry.getKey()).matcher(name).find()) {
                    matched = true;
                    check(entry.getValue(), field.getValue(), child, depth + 1, errors);
                }
            }
            if (!matched && schema.has("additionalProperties")) {
                check(schema.get("additionalProperties"), field.getValue(), child, depth + 1, errors);
            }
        }
    }

    private void checkArray(JsonNode schema, JsonNode value, String path, int depth, List<String> errors) {
        if (value.size() < schema.path("minItems").asLong(0)) errors.add(path + ": below minItems");
        if (value.size() > schema.path("maxItems").asLong(Long.MAX_VALUE)) errors.add(path + ": above maxItems");
        boolean unique = schema.path("uniqueItems").asBoolean();
        var seen = new HashSet<JsonNode>();
        for (int i = 0; i < value.size(); i++) {
            if (errors.size() >= MAX_ERRORS) return;
            var item = value.get(i);
            var child = path + "[" + i + "]";
            if (unique && !seen.add(comparable(item))) errors.add(child + ": violates uniqueItems");
            if (schema.has("items")) check(schema.get("items"), item, child, depth + 1, errors);
        }
    }

    private void checkString(JsonNode schema, String text, String path, List<String> errors) {
        int length = text.codePointCount(0, text.length());
        if (length < schema.path("minLength").asLong(0)) errors.add(path + ": below minLength");
        if (length > schema.path("maxLength").asLong(Long.MAX_VALUE)) errors.add(path + ": above maxLength");
        if (schema.has("pattern") && !Pattern.compile(schema.get("pattern").asText()).matcher(text).find()) {
            errors.add(path + ": does not match pattern");
        }
    }

    private void checkNumber(JsonNode schema, BigDecimal number, String path, List<String> errors) {
        if (schema.has("minimum") && number.compareTo(schema.get("minimum").decimalValue()) < 0) errors.add(path + ": below minimum");
        if (schema.has("maximum") && number.compareTo(schema.get("maximum").decimalValue()) > 0) errors.add(path + ": above maximum");
        if (schema.path("exclusiveMinimum").isNumber() && number.compareTo(schema.get("exclusiveMinimum").decimalValue()) <= 0) {
            errors.add(path + ": violates exclusiveMinimum");
        }
        if (schema.path("exclusiveMaximum").isNumber() && number.compareTo(schema.get("exclusiveMaximum").decimalValue()) >= 0) {
            errors.add(path + ": violates exclusiveMaximum");
        }
    }

    public record Result(String normalizedOutput, List<String> errors) {
        public Result {
            errors = List.copyOf(errors);
        }

        private static Result invalid(String error) {
            return new Result(null, List.of(error));
        }

        public boolean valid() {
            return errors.isEmpty();
        }
    }
}
