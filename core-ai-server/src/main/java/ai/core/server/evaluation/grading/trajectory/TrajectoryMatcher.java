package ai.core.server.evaluation.grading.trajectory;

import ai.core.server.evaluation.domain.EvalBodies;
import ai.core.utils.JsonUtil;
import com.fasterxml.jackson.databind.JsonNode;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Matching algorithms for tool-call sequences and JSON argument payloads.
 *
 * @author stephen
 */
public final class TrajectoryMatcher {
    public static boolean argsMatch(String expectedArgsJson, String actualArgsJson, String argMatchMode) {
        var mode = argMatchMode == null ? "SUBSET" : argMatchMode;
        if ("IGNORE".equals(mode)) return true;
        if (expectedArgsJson == null || expectedArgsJson.isBlank()) {
            return !"EXACT".equals(mode) || isEmptyJsonObject(actualArgsJson);
        }
        var expectedNode = parseJson(expectedArgsJson);
        var actualNode = parseJson(actualArgsJson);
        if (expectedNode == null || actualNode == null) return false;
        if ("EXACT".equals(mode)) return expectedNode.equals(actualNode);
        return jsonSubsetEquals(expectedNode, actualNode);
    }

    public static boolean jsonSubsetEquals(JsonNode expected, JsonNode actual) {
        if (expected == null) return true;
        if (actual == null) return false;
        if (expected.isObject()) {
            if (!actual.isObject()) return false;
            var fields = expected.properties().iterator();
            while (fields.hasNext()) {
                var entry = fields.next();
                if (!actual.has(entry.getKey())) return false;
                if (!jsonSubsetEquals(entry.getValue(), actual.get(entry.getKey()))) return false;
            }
            return true;
        }
        return expected.equals(actual);
    }

    public static MatchOutcome matchExact(List<EvalBodies.ExpectedToolCall> expected,
                                          List<EvalBodies.ToolCallRecord> actual,
                                          String defaultArgMode) {
        if (actual.size() != expected.size()) {
            return new MatchOutcome(0.0, 0, "expected " + expected.size() + " tool calls but got " + actual.size());
        }
        for (int i = 0; i < expected.size(); i++) {
            if (!callMatches(expected.get(i), actual.get(i), defaultArgMode)) {
                return new MatchOutcome(0.0, i, "mismatch at step " + i + ": expected " + expected.get(i).toolName
                    + " but got " + actual.get(i).toolName);
            }
        }
        return new MatchOutcome(1.0, expected.size(), null);
    }

    public static MatchOutcome matchInOrder(List<EvalBodies.ExpectedToolCall> expected,
                                            List<EvalBodies.ToolCallRecord> actual,
                                            String defaultArgMode) {
        int expIdx = 0;
        for (var act : actual) {
            if (expIdx < expected.size() && callMatches(expected.get(expIdx), act, defaultArgMode)) {
                expIdx++;
            }
        }
        if (expIdx == expected.size()) return new MatchOutcome(1.0, expIdx, null);
        return new MatchOutcome(0.0, expIdx, "missing expected tool call in order: " + expected.get(expIdx).toolName);
    }

    public static MatchOutcome matchAnyOrder(List<EvalBodies.ExpectedToolCall> expected,
                                             List<EvalBodies.ToolCallRecord> actual,
                                             String defaultArgMode) {
        int matched = countMultisetMatches(expected, actual, defaultArgMode);
        if (matched == expected.size()) return new MatchOutcome(1.0, matched, null);
        return new MatchOutcome(0.0, matched, "matched " + matched + " of " + expected.size() + " expected tool calls");
    }

    public static PrecisionRecallOutcome matchPrecisionRecall(List<EvalBodies.ExpectedToolCall> expected,
                                                              List<EvalBodies.ToolCallRecord> actual,
                                                              String defaultArgMode) {
        int matched = countMultisetMatches(expected, actual, defaultArgMode);
        double precision = actual.isEmpty() ? 0.0 : (double) matched / actual.size();
        double recall = expected.isEmpty() ? 0.0 : (double) matched / expected.size();
        double f1 = precision + recall == 0.0 ? 0.0 : 2.0 * precision * recall / (precision + recall);
        String detail = matched == expected.size() && matched == actual.size()
            ? null
            : "matched=" + matched + ", expected=" + expected.size() + ", actual=" + actual.size();
        return new PrecisionRecallOutcome(f1, precision, recall, matched, detail);
    }

    public static String summarizeNames(List<String> names) {
        return names.isEmpty() ? "[]" : String.join(" -> ", names);
    }

    public static List<String> expectedNames(List<EvalBodies.ExpectedToolCall> expected) {
        var names = new ArrayList<String>(expected.size());
        for (var call : expected) names.add(call.toolName);
        return names;
    }

    public static List<String> actualNames(List<EvalBodies.ToolCallRecord> actual) {
        var names = new ArrayList<String>(actual.size());
        for (var call : actual) names.add(call.toolName);
        return names;
    }

    private static int countMultisetMatches(List<EvalBodies.ExpectedToolCall> expected,
                                            List<EvalBodies.ToolCallRecord> actual,
                                            String defaultArgMode) {
        var used = new boolean[actual.size()];
        int matched = 0;
        for (var exp : expected) {
            int matchIdx = findUnusedMatch(exp, actual, used, defaultArgMode);
            if (matchIdx >= 0) {
                used[matchIdx] = true;
                matched++;
            }
        }
        return matched;
    }

    private static int findUnusedMatch(EvalBodies.ExpectedToolCall exp, List<EvalBodies.ToolCallRecord> actual,
                                       boolean[] used, String defaultArgMode) {
        for (int i = 0; i < actual.size(); i++) {
            if (!used[i] && callMatches(exp, actual.get(i), defaultArgMode)) return i;
        }
        return -1;
    }

    private static boolean callMatches(EvalBodies.ExpectedToolCall expected, EvalBodies.ToolCallRecord actual,
                                       String defaultArgMode) {
        if (!Objects.equals(expected.toolName, actual.toolName)) return false;
        var mode = expected.argMatchMode != null ? expected.argMatchMode : defaultArgMode;
        return argsMatch(expected.argsJson, actual.argsJson, mode);
    }

    private static boolean isEmptyJsonObject(String text) {
        if (text == null || text.isBlank()) return true;
        var node = parseJson(text);
        return node != null && node.isObject() && node.isEmpty();
    }

    private static JsonNode parseJson(String text) {
        if (text == null || text.isBlank()) return null;
        try {
            return JsonUtil.OBJECT_MAPPER.readTree(text);
        } catch (IOException e) {
            return null;
        }
    }

    private TrajectoryMatcher() {
    }

    public record MatchOutcome(double score, int matched, String failureDetail) {
    }

    public record PrecisionRecallOutcome(double f1, double precision, double recall, int matched, String failureDetail) {
    }
}
