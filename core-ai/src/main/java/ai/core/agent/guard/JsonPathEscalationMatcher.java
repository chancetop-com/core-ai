package ai.core.agent.guard;

import ai.core.utils.JsonUtil;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.TextNode;

import java.io.IOException;
import java.util.List;
import java.util.regex.Pattern;

/**
 * @author Lim Chen
 */
public final class JsonPathEscalationMatcher {
    private static final Pattern EXPRESSION = Pattern.compile("^\\$((?:\\.[a-zA-Z_][a-zA-Z_0-9-]*)+)\\s*(==|!=|>=|<=|>|<)\\s*(.+)$");
    private static final Pattern WORD = Pattern.compile("[a-zA-Z_][a-zA-Z0-9_-]*");

    private static Condition parse(String expression) {
        if (expression == null || expression.length() > 1024) throw new IllegalArgumentException("Invalid escalation condition");
        var match = EXPRESSION.matcher(expression.strip());
        if (!match.matches()) throw new IllegalArgumentException("Expected $.field comparison");
        var operator = match.group(2);
        var text = match.group(3);
        var value = literal(text);
        if (!value.isValueNode() || !value.isNumber() && !"==".equals(operator) && !"!=".equals(operator)) {
            throw new IllegalArgumentException("Expected a scalar value and a compatible operator");
        }
        return new Condition(match.group(1).replace('.', '/'), operator, value);
    }

    private static JsonNode literal(String text) {
        if (WORD.matcher(text).matches() && !List.of("true", "false", "null").contains(text)) return TextNode.valueOf(text);
        try {
            return JsonUtil.OBJECT_MAPPER.reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS,
                DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS).readTree(text);
        } catch (IOException e) {
            throw new IllegalArgumentException("Invalid comparison value", e);
        }
    }

    private final List<Condition> conditions;

    public JsonPathEscalationMatcher(List<String> expressions) {
        conditions = expressions == null ? List.of() : expressions.stream().map(JsonPathEscalationMatcher::parse).toList();
    }

    public boolean matches(String candidate) {
        if (conditions.isEmpty()) return false;
        if (candidate == null) return true;
        try {
            var root = JsonUtil.OBJECT_MAPPER.reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS,
                DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY, DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS).readTree(candidate);
            return !root.isObject() || conditions.stream().anyMatch(condition -> condition.matches(root));
        } catch (IOException e) {
            return true;
        }
    }

    private record Condition(String pointer, String operator, JsonNode expected) {
        boolean matches(JsonNode root) {
            var actual = root.at(pointer);
            if (actual.isMissingNode()) return false;
            if (!actual.isNumber() || !expected.isNumber()) {
                return "==".equals(operator) && actual.equals(expected) || "!=".equals(operator) && !actual.equals(expected);
            }
            return compare(actual.decimalValue().compareTo(expected.decimalValue()));
        }

        private boolean compare(int cmp) {
            if ("==".equals(operator)) return cmp == 0;
            if ("!=".equals(operator)) return cmp != 0;
            if (">".equals(operator)) return cmp > 0;
            if ("<".equals(operator)) return cmp < 0;
            if (">=".equals(operator)) return cmp >= 0;
            return cmp <= 0;
        }
    }
}
