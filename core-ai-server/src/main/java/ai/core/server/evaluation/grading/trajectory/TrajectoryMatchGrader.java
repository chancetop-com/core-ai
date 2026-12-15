package ai.core.server.evaluation.grading.trajectory;

import ai.core.server.evaluation.domain.EvalBodies;
import ai.core.server.evaluation.domain.EvalEnums;
import ai.core.server.evaluation.grading.EvalGrader;
import ai.core.server.evaluation.grading.GraderInputException;
import ai.core.server.evaluation.grading.GradingContext;
import ai.core.server.evaluation.grading.deterministic.DeterministicGraderSupport;
import ai.core.utils.JsonUtil;
import com.fasterxml.jackson.databind.JsonNode;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Deterministic tool-trajectory grader supporting exact, in-order, any-order, and precision/recall modes.
 *
 * @author stephen
 */
public class TrajectoryMatchGrader implements EvalGrader {
    private static final Set<String> MATCH_MODES = Set.of("EXACT", "IN_ORDER", "ANY_ORDER", "PRECISION_RECALL");
    private static final Set<String> ARG_MODES = Set.of("EXACT", "SUBSET", "IGNORE");

    @Override
    public EvalEnums.GraderKind kind() {
        return EvalEnums.GraderKind.TRAJECTORY_MATCH;
    }

    @Override
    public void validateDefinition(EvalBodies.GraderDefinition grader) {
        DeterministicGraderSupport.validateConfigJson(grader);
        parseConfig(grader);
    }

    @Override
    public List<String> validateCaseRequirements(EvalBodies.GraderDefinition grader, EvalBodies.CaseBody caseBody) {
        var ref = caseBody == null ? null : caseBody.reference;
        if (ref == null || ref.trajectory == null || ref.trajectory.isEmpty()) {
            return List.of("grader " + grader.id + " requires reference.trajectory");
        }
        return List.of();
    }

    @Override
    public Double grade(EvalBodies.GraderDefinition grader, GradingContext context, EvalBodies.GraderResult result) {
        var evalCase = context.evalCase();
        var expected = evalCase == null || evalCase.reference == null ? null : evalCase.reference.trajectory;
        if (expected == null || expected.isEmpty()) {
            throw new GraderInputException("reference.trajectory is required for TRAJECTORY_MATCH");
        }
        var config = parseConfig(grader);
        var actual = filterIgnored(context.trajectory(), config.ignoredTools());
        addMetric(result, "step_count", (double) actual.size(), "count", "LOWER_IS_BETTER");
        if ("PRECISION_RECALL".equals(config.matchMode())) {
            return gradePrecisionRecall(expected, actual, config.defaultArgMatchMode(), result);
        }
        var outcome = switch (config.matchMode()) {
            case "EXACT" -> TrajectoryMatcher.matchExact(expected, actual, config.defaultArgMatchMode());
            case "IN_ORDER" -> TrajectoryMatcher.matchInOrder(expected, actual, config.defaultArgMatchMode());
            case "ANY_ORDER" -> TrajectoryMatcher.matchAnyOrder(expected, actual, config.defaultArgMatchMode());
            default -> throw new IllegalArgumentException("unsupported matchMode: " + config.matchMode());
        };
        if (outcome.failureDetail() != null) {
            result.feedback = outcome.failureDetail();
            addEvidence(result, expected, actual);
        }
        return outcome.score();
    }

    private Double gradePrecisionRecall(List<EvalBodies.ExpectedToolCall> expected,
                                        List<EvalBodies.ToolCallRecord> actual,
                                        String defaultArgMode, EvalBodies.GraderResult result) {
        var outcome = TrajectoryMatcher.matchPrecisionRecall(expected, actual, defaultArgMode);
        addMetric(result, "tool_precision", outcome.precision(), "ratio", "HIGHER_IS_BETTER");
        addMetric(result, "tool_recall", outcome.recall(), "ratio", "HIGHER_IS_BETTER");
        if (outcome.failureDetail() != null) {
            result.feedback = outcome.failureDetail();
            addEvidence(result, expected, actual);
        }
        return outcome.f1();
    }

    private List<EvalBodies.ToolCallRecord> filterIgnored(EvalBodies.EvalTrajectory trajectory, Set<String> ignoredTools) {
        if (trajectory == null || trajectory.toolCalls == null || trajectory.toolCalls.isEmpty()) {
            return List.of();
        }
        var filtered = new ArrayList<EvalBodies.ToolCallRecord>(trajectory.toolCalls.size());
        for (var call : trajectory.toolCalls) {
            if (call == null || call.toolName == null) continue;
            if (!ignoredTools.contains(call.toolName)) filtered.add(call);
        }
        return filtered;
    }

    private void addMetric(EvalBodies.GraderResult result, String name, Double value, String unit, String direction) {
        var metric = new EvalBodies.MetricValue();
        metric.name = name;
        metric.value = value;
        metric.unit = unit;
        metric.direction = direction;
        result.metrics.add(metric);
    }

    private void addEvidence(EvalBodies.GraderResult result, List<EvalBodies.ExpectedToolCall> expected,
                             List<EvalBodies.ToolCallRecord> actual) {
        var evidence = new EvalBodies.Evidence();
        evidence.kind = "TRAJECTORY";
        evidence.expected = TrajectoryMatcher.summarizeNames(TrajectoryMatcher.expectedNames(expected));
        evidence.actual = TrajectoryMatcher.summarizeNames(TrajectoryMatcher.actualNames(actual));
        result.evidence.add(evidence);
    }

    private Config parseConfig(EvalBodies.GraderDefinition grader) {
        if (grader.configJson == null || grader.configJson.isBlank()) {
            return new Config("EXACT", "SUBSET", Set.of());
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
        var matchMode = readOptionalMode(root, "matchMode", "EXACT", MATCH_MODES, grader.id);
        var argMode = readOptionalMode(root, "defaultArgMatchMode", "SUBSET", ARG_MODES, grader.id);
        var ignored = readIgnoredTools(root, grader.id);
        return new Config(matchMode, argMode, ignored);
    }

    private String readOptionalMode(JsonNode root, String field, String fallback, Set<String> allowed, String graderId) {
        if (!root.has(field) || root.get(field).isNull()) return fallback;
        var node = root.get(field);
        if (!node.isTextual() || !allowed.contains(node.textValue())) {
            throw new IllegalArgumentException("grader " + graderId + " config." + field + " must be one of " + allowed);
        }
        return node.textValue();
    }

    private Set<String> readIgnoredTools(JsonNode root, String graderId) {
        if (!root.has("ignoredTools") || root.get("ignoredTools").isNull()) return Set.of();
        var node = root.get("ignoredTools");
        if (!node.isArray()) {
            throw new IllegalArgumentException("grader " + graderId + " config.ignoredTools must be an array");
        }
        var ignored = new HashSet<String>();
        for (var item : node) {
            if (!item.isTextual() || item.textValue().isBlank()) {
                throw new IllegalArgumentException("grader " + graderId + " config.ignoredTools must contain non-blank strings");
            }
            ignored.add(item.textValue());
        }
        return ignored;
    }

    private record Config(String matchMode, String defaultArgMatchMode, Set<String> ignoredTools) {
    }
}
