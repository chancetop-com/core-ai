package ai.core.server.evaluation.grading.deterministic;

import ai.core.server.evaluation.domain.EvalBodies;
import ai.core.server.evaluation.grading.GraderInputException;
import ai.core.server.evaluation.grading.GradingContext;
import ai.core.utils.JsonUtil;
import com.fasterxml.jackson.databind.JsonNode;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Shared validation, normalization and reference-matching helpers for deterministic graders.
 *
 * @author stephen
 */
public final class DeterministicGraderSupport {
    public static final int MAX_OUTPUT_LENGTH = 256 * 1024;
    private static final int MAX_PATTERN_LENGTH = 500;
    private static final Pattern NESTED_QUANTIFIER = Pattern.compile("\\([^)]*[+*][^)]*\\)[+*]");

    public static String requireOutput(GradingContext context) {
        var output = context.actualOutput();
        if (output == null) {
            throw new GraderInputException("actual output is missing");
        }
        if (output.length() > MAX_OUTPUT_LENGTH) {
            throw new GraderInputException("actual output exceeds the grader input limit");
        }
        return output;
    }

    public static String normalize(String value, String normalization) {
        var mode = normalization == null ? "TRIM" : normalization;
        return switch (mode) {
            case "NONE" -> value;
            case "TRIM" -> value.trim();
            case "TRIM_LOWERCASE" -> value.trim().toLowerCase(Locale.ROOT);
            case "COLLAPSE_WHITESPACE" -> value.trim().replaceAll("\\s+", " ");
            default -> throw new GraderInputException("unsupported normalization: " + normalization);
        };
    }

    public static void validatePattern(String pattern) {
        if (pattern.length() > MAX_PATTERN_LENGTH) {
            throw new IllegalArgumentException("regex pattern is too long");
        }
        if (NESTED_QUANTIFIER.matcher(pattern).find()) {
            throw new IllegalArgumentException("regex pattern contains a nested quantifier");
        }
        Pattern.compile(pattern);
    }

    public static void validateConfigJson(EvalBodies.GraderDefinition grader) {
        if (grader.configJson == null || grader.configJson.isBlank()) return;
        JsonNode root;
        try {
            root = JsonUtil.OBJECT_MAPPER.readTree(grader.configJson);
        } catch (IOException e) {
            throw new IllegalArgumentException("grader " + grader.id + " configJson must be valid JSON", e);
        }
        if (root == null || !root.isObject()) {
            throw new IllegalArgumentException("grader " + grader.id + " configJson must be a JSON object");
        }
    }

    public static String configString(EvalBodies.GraderDefinition grader, String configKey, String legacyValue) {
        if (grader.configJson != null && !grader.configJson.isBlank()) {
            var value = readConfigText(grader, configKey);
            if (value != null) return value;
        }
        return legacyValue;
    }

    public static List<String> referenceCandidates(EvalBodies.CaseBody caseBody, String mode) {
        var reference = caseBody == null ? null : caseBody.reference;
        if (reference == null) throw new GraderInputException("reference is missing");
        var candidates = new ArrayList<String>();
        if (reference.output != null) candidates.add(reference.output);
        if (reference.answers != null) candidates.addAll(reference.answers);
        if (candidates.isEmpty()) {
            throw new GraderInputException("reference.output or reference.answers is required for " + mode);
        }
        return candidates;
    }

    public static List<String> validateReferenceTextRequirements(EvalBodies.GraderDefinition grader, EvalBodies.CaseBody caseBody) {
        var reference = caseBody == null ? null : caseBody.reference;
        boolean hasOutput = reference != null && reference.output != null;
        boolean hasAnswers = reference != null && reference.answers != null && !reference.answers.isEmpty();
        if (!hasOutput && !hasAnswers) {
            return List.of("grader " + grader.id + " requires reference.output or reference.answers");
        }
        return List.of();
    }

    private static String readConfigText(EvalBodies.GraderDefinition grader, String configKey) {
        try {
            var root = JsonUtil.OBJECT_MAPPER.readTree(grader.configJson);
            if (root == null || !root.isObject() || !root.has(configKey) || root.get(configKey).isNull()) {
                return null;
            }
            var node = root.get(configKey);
            if (!node.isTextual()) {
                throw new IllegalArgumentException("grader " + grader.id + " config." + configKey + " must be a string");
            }
            return node.textValue();
        } catch (IOException e) {
            throw new IllegalArgumentException("grader " + grader.id + " configJson must be valid JSON", e);
        }
    }

    private DeterministicGraderSupport() {
    }
}
