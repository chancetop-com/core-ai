package ai.core.server.evaluation.grading.trajectory;

import ai.core.server.evaluation.domain.EvalBodies;
import ai.core.server.evaluation.domain.EvalEnums;
import ai.core.server.evaluation.grading.EvalGraderEngine;
import ai.core.server.evaluation.grading.EvalGraderRegistry;
import ai.core.server.evaluation.grading.GradingContext;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * @author stephen
 */
class TrajectoryMatchGraderTest {
    private final TrajectoryMatchGrader grader = new TrajectoryMatchGrader();

    @Test
    void exactModeChecksSequenceAndSubsetArgs() {
        var def = definition("{\"matchMode\":\"EXACT\",\"defaultArgMatchMode\":\"SUBSET\"}");
        var evalCase = evalCase(List.of(
            expected("search", "{\"q\":\"weather\"}", null),
            expected("format", "{\"unit\":\"C\"}", null)));
        var trajectory = trajectory(
            call("search", "{\"q\":\"weather\",\"limit\":5}"),
            call("format", "{\"unit\":\"C\",\"locale\":\"en\"}"));

        var result = newResult();
        double score = grader.grade(def, context(evalCase, trajectory), result);
        assertEquals(1.0, score, 1e-9);
        assertEquals(2.0, metricValue(result, "step_count"), 1e-9);

        var extraCallTrajectory = trajectory(
            call("search", "{\"q\":\"weather\"}"),
            call("log", "{}"),
            call("format", "{\"unit\":\"C\"}"));
        var failedResult = newResult();
        assertEquals(0.0, grader.grade(def, context(evalCase, extraCallTrajectory), failedResult), 1e-9);
        assertFalse(failedResult.evidence.isEmpty());
    }

    @Test
    void inOrderAndAnyOrderRespectOrderingRulesAndIgnoredTools() {
        var evalCase = evalCase(List.of(
            expected("fetch", "{\"id\":1}", null),
            expected("summarize", null, null)));
        var inOrderWithNoise = trajectory(
            call("telemetry", "{}"),
            call("fetch", "{\"id\":1}"),
            call("cache_put", "{}"),
            call("summarize", "{}"));
        var reversed = trajectory(
            call("summarize", "{}"),
            call("fetch", "{\"id\":1}"));

        var inOrderDef = definition("{\"matchMode\":\"IN_ORDER\",\"ignoredTools\":[\"telemetry\"]}");
        assertEquals(1.0, grader.grade(inOrderDef, context(evalCase, inOrderWithNoise), newResult()), 1e-9);
        assertEquals(0.0, grader.grade(inOrderDef, context(evalCase, reversed), newResult()), 1e-9);

        var anyOrderDef = definition("{\"matchMode\":\"ANY_ORDER\"}");
        assertEquals(1.0, grader.grade(anyOrderDef, context(evalCase, reversed), newResult()), 1e-9);

        var exactIgnoredDef = definition("{\"matchMode\":\"EXACT\",\"ignoredTools\":[\"telemetry\",\"cache_put\"]}");
        assertEquals(1.0, grader.grade(exactIgnoredDef, context(evalCase, inOrderWithNoise), newResult()), 1e-9);
    }

    @Test
    void argMatchModesAndPerCallOverride() {
        var exactArgsDef = definition("{\"matchMode\":\"EXACT\",\"defaultArgMatchMode\":\"EXACT\"}");
        var evalCase = evalCase(List.of(
            expected("search", "{\"q\":\"core\"}", null),
            expected("notify", "{\"channel\":\"ops\"}", "IGNORE")));
        var matching = trajectory(
            call("search", "{\"q\":\"core\"}"),
            call("notify", "{\"channel\":\"other\",\"extra\":true}"));
        assertEquals(1.0, grader.grade(exactArgsDef, context(evalCase, matching), newResult()), 1e-9);

        var extraArgOnExact = trajectory(
            call("search", "{\"q\":\"core\",\"extra\":1}"),
            call("notify", "{\"channel\":\"other\"}"));
        assertEquals(0.0, grader.grade(exactArgsDef, context(evalCase, extraArgOnExact), newResult()), 1e-9);
    }

    @Test
    void precisionRecallComputesF1AndBoundedScoreVerdict() {
        var def = definition("{\"matchMode\":\"PRECISION_RECALL\"}");
        def.mode = "BOUNDED_SCORE";
        def.passMin = 0.6;
        def.failMax = 0.59;
        var evalCase = evalCase(List.of(
            expected("a", null, "IGNORE"),
            expected("b", null, "IGNORE")));
        var trajectory = trajectory(
            call("a", "{}"),
            call("c", "{}"),
            call("d", "{}"));

        var result = newResult();
        double score = grader.grade(def, context(evalCase, trajectory), result);
        assertEquals(1.0 / 3.0, metricValue(result, "tool_precision"), 1e-9);
        assertEquals(0.5, metricValue(result, "tool_recall"), 1e-9);
        assertEquals(0.4, score, 1e-9);
        assertEquals(3.0, metricValue(result, "step_count"), 1e-9);

        var engine = new EvalGraderEngine();
        engine.setRegistry(new EvalGraderRegistry());
        var suite = new EvalBodies.GraderSuiteBody();
        suite.graders = List.of(def);
        var bundle = engine.grade(suite, context(evalCase, trajectory));
        assertEquals(EvalEnums.Verdict.FAIL.name(), bundle.results.get(0).verdict);
        assertEquals(0.4, bundle.results.get(0).score, 1e-9);
    }

    @Test
    void emptyTrajectoryAndMalformedArgsReturnFailWithEvidenceInsteadOfCrashing() {
        var def = definition("{\"matchMode\":\"EXACT\",\"defaultArgMatchMode\":\"SUBSET\"}");
        var evalCase = evalCase(List.of(expected("search", "{\"q\":\"x\"}", null)));

        var emptyResult = newResult();
        assertEquals(0.0, grader.grade(def, context(evalCase, trajectory()), emptyResult), 1e-9);
        assertFalse(emptyResult.evidence.isEmpty());

        var badArgsResult = newResult();
        assertEquals(0.0, grader.grade(def, context(evalCase, trajectory(call("search", "{not-json"))), badArgsResult), 1e-9);
        assertFalse(badArgsResult.evidence.isEmpty());
    }

    @Test
    void validatesConfigAndCaseRequirements() {
        var invalidConfig = definition("{\"matchMode\":\"UNKNOWN\"}");
        assertThrows(IllegalArgumentException.class, () -> grader.validateDefinition(invalidConfig));

        var validDef = definition("{\"matchMode\":\"EXACT\"}");
        var emptyCase = new EvalBodies.CaseBody();
        emptyCase.caseId = "c-empty";
        emptyCase.reference = new EvalBodies.CaseReference();
        var errors = grader.validateCaseRequirements(validDef, emptyCase);
        assertFalse(errors.isEmpty());
        assertTrue(errors.get(0).contains("reference.trajectory"));
    }

    private EvalBodies.GraderResult newResult() {
        var result = new EvalBodies.GraderResult();
        result.metrics = new ArrayList<>();
        result.evidence = new ArrayList<>();
        return result;
    }

    private double metricValue(EvalBodies.GraderResult result, String name) {
        return result.metrics.stream()
            .filter(m -> name.equals(m.name))
            .findFirst()
            .orElseThrow()
            .value;
    }

    private EvalBodies.GraderDefinition definition(String configJson) {
        var def = new EvalBodies.GraderDefinition();
        def.id = "traj";
        def.kind = EvalEnums.GraderKind.TRAJECTORY_MATCH.name();
        def.mode = "BOOLEAN";
        def.required = Boolean.TRUE;
        def.defaultApplicable = Boolean.TRUE;
        def.configJson = configJson;
        return def;
    }

    private EvalBodies.CaseBody evalCase(List<EvalBodies.ExpectedToolCall> expected) {
        var body = new EvalBodies.CaseBody();
        body.caseId = "c1";
        body.input = new EvalBodies.CaseInput();
        body.input.text = "run tools";
        body.reference = new EvalBodies.CaseReference();
        body.reference.trajectory = expected;
        return body;
    }

    private EvalBodies.ExpectedToolCall expected(String name, String argsJson, String mode) {
        var call = new EvalBodies.ExpectedToolCall();
        call.toolName = name;
        call.argsJson = argsJson;
        call.argMatchMode = mode;
        return call;
    }

    private EvalBodies.EvalTrajectory trajectory(EvalBodies.ToolCallRecord... calls) {
        var trajectory = new EvalBodies.EvalTrajectory();
        trajectory.toolCalls = List.of(calls);
        trajectory.turnCount = calls.length;
        return trajectory;
    }

    private EvalBodies.ToolCallRecord call(String name, String argsJson) {
        var record = new EvalBodies.ToolCallRecord();
        record.toolName = name;
        record.argsJson = argsJson;
        record.status = "MOCKED";
        record.result = "ok";
        return record;
    }

    private GradingContext context(EvalBodies.CaseBody evalCase, EvalBodies.EvalTrajectory trajectory) {
        return new GradingContext(evalCase, null, EvalEnums.ExecutionResult.SUCCEEDED,
            "done", trajectory, null, null, null, "suite-1");
    }
}
