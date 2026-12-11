package ai.core.decision;

import ai.core.utils.JsonUtil;
import core.framework.util.Strings;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Parses the JSON form accepted by the {@code decide} tool into {@link DecisionQuestion} values.
 *
 * @author Stephen
 */
public final class DecisionQuestionParser {
    public static List<DecisionQuestion> parse(String json) {
        if (Strings.isBlank(json)) throw new IllegalArgumentException("questions is required");
        Object parsed;
        try {
            parsed = JsonUtil.fromJson(Object.class, json);
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("questions must be valid JSON: " + e.getMessage(), e);
        }
        var questions = new ArrayList<DecisionQuestion>();
        if (parsed instanceof List<?> list) {
            for (var item : list) {
                if (!(item instanceof Map<?, ?> map)) throw new IllegalArgumentException("each question must be an object");
                questions.add(question(string(map.get("name")), map));
            }
        } else if (parsed instanceof Map<?, ?> map) {
            for (var entry : map.entrySet()) {
                if (!(entry.getValue() instanceof Map<?, ?> item)) {
                    throw new IllegalArgumentException("question '" + entry.getKey() + "' must be an object");
                }
                questions.add(question(String.valueOf(entry.getKey()), item));
            }
        } else {
            throw new IllegalArgumentException("questions must be a JSON array or object");
        }
        if (questions.isEmpty()) throw new IllegalArgumentException("questions is required");
        return questions;
    }

    private static DecisionQuestion question(String name, Map<?, ?> value) {
        if (Strings.isBlank(name)) throw new IllegalArgumentException("question name is required");
        var type = DecisionType.from(string(value.get("type")));
        if (type == null) throw new IllegalArgumentException("unsupported question type for '" + name + "': " + value.get("type"));
        var instructions = string(value.get("instructions"));
        var criteria = value.get("criteria");
        if (type == DecisionType.SCORE) {
            return new DecisionQuestion(name, type, instructions, null, levels(criteria));
        }
        if (type == DecisionType.NOUL && criteria == null) {
            return new DecisionQuestion(name, type, instructions, null, null);
        }
        return new DecisionQuestion(name, type, instructions, options(criteria), null);
    }

    private static List<String> levels(Object value) {
        var parsed = parseEmbeddedJson(value);
        if (!(parsed instanceof List<?> list)) {
            throw new IllegalArgumentException("score criteria must be an ordered JSON array of levels");
        }
        var levels = new ArrayList<String>(list.size());
        for (var level : list) {
            if (level instanceof Map<?, ?> map && map.get("label") != null) {
                levels.add(String.valueOf(map.get("label")));
            } else if (level != null) {
                levels.add(level instanceof String text ? text : JsonUtil.toJson(level));
            }
        }
        if (levels.isEmpty()) throw new IllegalArgumentException("score criteria must contain at least one level");
        return levels;
    }

    private static Map<String, String> options(Object value) {
        var parsed = parseEmbeddedJson(value);
        if (!(parsed instanceof Map<?, ?> map) || map.isEmpty()) {
            throw new IllegalArgumentException("noul/choice criteria must be a JSON object of label -> description");
        }
        var options = new LinkedHashMap<String, String>();
        for (var entry : map.entrySet()) {
            options.put(String.valueOf(entry.getKey()), entry.getValue() == null ? null : String.valueOf(entry.getValue()));
        }
        return options;
    }

    private static Object parseEmbeddedJson(Object value) {
        if (!(value instanceof String text)) return value;
        var trimmed = text.trim();
        if (!(trimmed.startsWith("{") && trimmed.endsWith("}") || trimmed.startsWith("[") && trimmed.endsWith("]"))) {
            return value;
        }
        try {
            return JsonUtil.fromJson(Object.class, trimmed);
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("criteria is not valid JSON: " + e.getMessage(), e);
        }
    }

    private static String string(Object value) {
        return value instanceof String text ? text : null;
    }

    private DecisionQuestionParser() {
    }
}
