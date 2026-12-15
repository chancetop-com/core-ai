package ai.core.server.evaluation.grading.model;

import ai.core.server.evaluation.domain.EvalBodies;
import ai.core.utils.JsonUtil;
import com.fasterxml.jackson.databind.JsonNode;

import java.io.IOException;
import java.util.Set;

/**
 * Parses and validates typed JSON configuration objects for model-based judge graders.
 *
 * @author stephen
 */
public final class JudgeConfigSupport {
    public static final int DEFAULT_TIMEOUT_SECONDS = 30;
    public static final int MIN_TIMEOUT_SECONDS = 5;
    public static final int MAX_TIMEOUT_SECONDS = 180;

    public static JsonNode requireObject(EvalBodies.GraderDefinition grader) {
        if (grader.configJson == null || grader.configJson.isBlank()) {
            throw new IllegalArgumentException("grader " + grader.id + " requires configJson with modelAlias");
        }
        JsonNode root;
        try {
            root = JsonUtil.OBJECT_MAPPER.readTree(grader.configJson);
        } catch (IOException e) {
            throw new IllegalArgumentException("grader " + grader.id + " configJson must be valid JSON", e);
        }
        if (root == null || !root.isObject()) {
            throw new IllegalArgumentException("grader " + grader.id + " configJson must be a JSON object");
        }
        return root;
    }

    public static String requireModelAlias(JsonNode root, String graderId) {
        var alias = optionalString(root, "modelAlias", graderId);
        if (alias == null || alias.isBlank()) {
            throw new IllegalArgumentException("grader " + graderId + " config.modelAlias is required");
        }
        return alias;
    }

    public static int readTimeoutSeconds(JsonNode root, String graderId) {
        if (!root.has("timeoutSeconds") || root.get("timeoutSeconds").isNull()) {
            return DEFAULT_TIMEOUT_SECONDS;
        }
        var node = root.get("timeoutSeconds");
        if (!node.isIntegralNumber()) {
            throw new IllegalArgumentException("grader " + graderId + " config.timeoutSeconds must be an integer");
        }
        int value = node.intValue();
        if (value < MIN_TIMEOUT_SECONDS || value > MAX_TIMEOUT_SECONDS) {
            throw new IllegalArgumentException("grader " + graderId + " config.timeoutSeconds must be between "
                + MIN_TIMEOUT_SECONDS + " and " + MAX_TIMEOUT_SECONDS);
        }
        return value;
    }

    public static String optionalString(JsonNode root, String field, String graderId) {
        if (!root.has(field) || root.get(field).isNull()) return null;
        var node = root.get(field);
        if (!node.isTextual()) {
            throw new IllegalArgumentException("grader " + graderId + " config." + field + " must be a string");
        }
        return node.textValue();
    }

    public static boolean optionalBoolean(JsonNode root, String field, boolean defaultValue, String graderId) {
        if (!root.has(field) || root.get(field).isNull()) return defaultValue;
        var node = root.get(field);
        if (!node.isBoolean()) {
            throw new IllegalArgumentException("grader " + graderId + " config." + field + " must be a boolean");
        }
        return node.booleanValue();
    }

    public static Integer optionalNonNegativeInt(JsonNode root, String field, String graderId) {
        if (!root.has(field) || root.get(field).isNull()) return null;
        var node = root.get(field);
        if (!node.isIntegralNumber() || node.intValue() < 0) {
            throw new IllegalArgumentException("grader " + graderId + " config." + field + " must be a non-negative integer");
        }
        return node.intValue();
    }

    public static String optionalEnum(JsonNode root, String field, String defaultValue, Set<String> allowed, String graderId) {
        var value = optionalString(root, field, graderId);
        if (value == null || value.isBlank()) return defaultValue;
        if (!allowed.contains(value)) {
            throw new IllegalArgumentException("grader " + graderId + " config." + field + " must be one of " + allowed);
        }
        return value;
    }

    public static String resolveExpectedRouteFingerprint(EvalBodies.GraderDefinition grader, JsonNode root) {
        if (grader.expectedRouteFingerprint != null && !grader.expectedRouteFingerprint.isBlank()) {
            return grader.expectedRouteFingerprint;
        }
        return optionalString(root, "expectedRouteFingerprint", grader.id);
    }

    private JudgeConfigSupport() {
    }
}
