package ai.core.server.evaluation;

import ai.core.server.evaluation.domain.EvalBodies;
import ai.core.server.evaluation.domain.EvalEnums;
import ai.core.server.evaluation.domain.EvalRunEntity;
import ai.core.server.evaluation.domain.EvalTrialEntity;
import ai.core.server.evaluation.service.EvalReportBuilder;
import ai.core.server.trace.service.ModelPricingService;
import ai.core.server.web.EvaluationViews;
import ai.core.utils.JsonUtil;
import org.junit.jupiter.api.Test;

import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * @author stephen
 */
class EvalReportBuilderTest {
    private final EvalReportBuilder builder = new EvalReportBuilder();

    @Test
    void plannedDenominatorKeepsMissingResults() {
        var trials = new ArrayList<EvalTrialEntity>();
        for (int i = 0; i < 6; i++) trials.add(trial("c" + i, EvalEnums.TaskResult.SUCCESS));
        for (int i = 6; i < 8; i++) trials.add(trial("c" + i, EvalEnums.TaskResult.FAILURE));
        for (int i = 8; i < 10; i++) trials.add(trial("c" + i, EvalEnums.TaskResult.UNMEASURED));
        var report = builder.build(spec(10), trials);
        assertEquals(10, report.plannedTrials);
        assertEquals(6, report.success);
        assertEquals(2, report.failure);
        assertEquals(2, report.unmeasured);
        assertEquals(0.6, report.successLowerBound);
        assertEquals(0.8, report.successUpperBound);
        assertEquals(0.8, report.measurementCoverage);
        assertEquals(0.75, report.measuredSuccessRate);
        assertEquals(0.6, report.weightedSuccessLowerBound);
        assertEquals(0.8, report.weightedSuccessUpperBound);
    }

    @Test
    void repeatTriStateDoesNotHideUnknownOrKnownFailure() {
        var trials = List.of(
            trial("mixed", EvalEnums.TaskResult.SUCCESS),
            trial("mixed", EvalEnums.TaskResult.FAILURE),
            trial("unknown", EvalEnums.TaskResult.UNMEASURED),
            trial("failed-unknown", EvalEnums.TaskResult.FAILURE),
            trial("failed-unknown", EvalEnums.TaskResult.UNMEASURED));
        var report = builder.build(spec(1), trials);
        var mixed = report.cases.stream().filter(c -> "mixed".equals(c.caseId)).findFirst().orElseThrow();
        assertTrue(mixed.anySuccess);
        assertFalse(mixed.allSuccess);
        assertEquals(0.5, mixed.successFraction);
        var unknown = report.cases.stream().filter(c -> "unknown".equals(c.caseId)).findFirst().orElseThrow();
        assertNull(unknown.anySuccess);
        assertNull(unknown.allSuccess);
        var failedUnknown = report.cases.stream().filter(c -> "failed-unknown".equals(c.caseId)).findFirst().orElseThrow();
        assertNull(failedUnknown.anySuccess);
        assertFalse(failedUnknown.allSuccess);
    }

    @Test
    void emptySelectionDoesNotClaimSuccess() {
        var report = builder.build(spec(0), List.of());
        assertEquals(0, report.plannedTrials);
        assertNull(report.successLowerBound);
        assertNull(report.measuredSuccessRate);
        assertTrue(report.notes.stream().anyMatch(note -> note.contains("cost")));
    }

    @Test
    void aggregatesContinuousScoresMetricSummariesAndPricingCoverage() {
        var pricing = mock(ModelPricingService.class);
        when(pricing.resolve(eq("gpt-5-mini"), any(), any(), any(), any(), any(), any(), any()))
            .thenReturn(new ModelPricingService.Price(0.012, "EXACT", "gpt-5-mini", null, null));
        when(pricing.resolve(eq("unknown-model"), any(), any(), any(), any(), any(), any(), any()))
            .thenReturn(new ModelPricingService.Price(null, null, null, null, null));

        var pricedBuilder = new EvalReportBuilder();
        pricedBuilder.setModelPricingService(pricing);

        var t1 = trial("c0", EvalEnums.TaskResult.SUCCESS);
        t1.usageJson = usageJson("gpt-5-mini", 100, 50, 0.003);
        t1.gradingJson = gradingJson("traj", "COMPLETED", 0.25, Map.of("tool_precision", 0.5, "step_count", 2.0));

        var t2 = trial("c1", EvalEnums.TaskResult.SUCCESS);
        t2.usageJson = usageJson("gpt-5-mini", 200, 100, 0.005);
        t2.gradingJson = gradingJson("traj", "COMPLETED", 0.75, Map.of("tool_precision", 1.0, "step_count", 4.0));

        var t3 = trial("c2", EvalEnums.TaskResult.UNMEASURED);
        t3.usageJson = usageJson("gpt-5-mini", 50, 10, 0.002);
        t3.gradingJson = gradingJson("traj", "ERROR", 0.0, Map.of("tool_precision", 0.0));

        var fullReport = pricedBuilder.build(spec(3), List.of(t1, t2, t3));
        assertEquals(Boolean.TRUE, fullReport.costKnown);
        assertEquals(1.0, fullReport.costCoverage, 1e-9);
        assertEquals(0.036, fullReport.targetCostUsd, 1e-9);
        assertEquals(0.010, fullReport.judgeCostUsd, 1e-9);
        assertEquals(0.046, fullReport.totalCostUsd, 1e-9);

        var grader = fullReport.graders.get(0);
        assertEquals(0.50, grader.meanScore, 1e-9);
        assertEquals(0.50, grader.p50Score, 1e-9);
        assertEquals(0.25, grader.minScore, 1e-9);
        assertEquals(0.75, grader.maxScore, 1e-9);
        var precision = grader.metricSummaries.stream()
            .filter(m -> "tool_precision".equals(m.name)).findFirst().orElseThrow();
        assertEquals(0.75, precision.mean, 1e-9);
        assertEquals(2, precision.count);

        var tUnpriced = trial("c3", EvalEnums.TaskResult.SUCCESS);
        tUnpriced.usageJson = usageJson("unknown-model", 100, 20, null);
        var partialReport = pricedBuilder.build(spec(2), List.of(t1, tUnpriced));
        assertNotEquals(Boolean.TRUE, partialReport.costKnown);
        assertEquals(0.5, partialReport.costCoverage, 1e-9);
        assertEquals(0.012, partialReport.targetCostUsd, 1e-9);
        assertTrue(partialReport.notes.stream().anyMatch(n -> n.contains("cost is partially known")));
    }

    @Test
    void legacyV1JsonBodiesRemainReadableAndCompatible() {
        var legacyReportJson = """
            {"plannedTrials":2,"success":2,"failure":0,"unmeasured":0,"costKnown":false,"graders":[{"graderId":"exact","required":true,"applicable":2,"completed":2,"pass":2,"fail":0,"indeterminate":0,"error":0,"notRunTargetFailed":0,"passRate":1.0}]}
            """;
        var report = JsonUtil.fromJson(EvalBodies.RunReport.class, legacyReportJson);
        assertEquals(2, report.plannedTrials);
        assertNull(report.targetCostUsd);
        assertNull(report.graders.get(0).meanScore);
        assertNotNull(EvaluationViews.report(report));

        var legacySnapshotJson = """
            {"agentId":"a1","source":"PUBLISHED","model":"gpt-5-mini","memoryEnabled":false}
            """;
        var snapshot = JsonUtil.fromJson(EvalBodies.CandidateSnapshotBody.class, legacySnapshotJson);
        assertEquals("a1", snapshot.agentId);
        assertNull(snapshot.declaredTools);

        var legacySuiteJson = """
            {"graders":[{"id":"exact","kind":"EXACT_MATCH","required":true,"scoreType":"BOOLEAN"}]}
            """;
        var suite = JsonUtil.fromJson(EvalBodies.GraderSuiteBody.class, legacySuiteJson);
        assertEquals(1, suite.graders.size());
        assertNull(suite.graders.get(0).expectedRouteFingerprint);

        var legacyRun = new EvalRunEntity();
        legacyRun.id = "r1";
        legacyRun.status = EvalEnums.RunStatus.COMPLETED;
        var runView = EvaluationViews.run(legacyRun);
        assertEquals("OFFLINE", runView.runMode);
        assertNull(runView.regradeOfRunId);
    }

    @Test
    void resolvesSimulatorCostWithoutDoubleCountingAndTracksPricingCompleteness() {
        var pricing = mock(ModelPricingService.class);
        when(pricing.resolve(eq("gpt-5-mini"), any(), any(), any(), any(), any(), any(), any()))
            .thenReturn(new ModelPricingService.Price(0.010, "EXACT", "gpt-5-mini", null, null));
        when(pricing.resolve(eq("sim-priced"), any(), any(), any(), any(), any(), any(), any()))
            .thenReturn(new ModelPricingService.Price(0.004, "EXACT", "sim-priced", null, null));
        when(pricing.resolve(eq("sim-unpriced"), any(), any(), any(), any(), any(), any(), any()))
            .thenReturn(new ModelPricingService.Price(null, null, null, null, null));

        var pricedBuilder = new EvalReportBuilder();
        pricedBuilder.setModelPricingService(pricing);

        var t1 = trial("c0", EvalEnums.TaskResult.SUCCESS);
        t1.usageJson = usageJson("gpt-5-mini", 100, 50, 0.002);
        t1.simulatorUsageJson = """
            [{"turnIndex":2,"model":"sim-priced","resolvedModel":"sim-priced","inputTokens":80,"outputTokens":20},
             {"turnIndex":3,"model":"sim-priced","resolvedModel":"sim-priced","inputTokens":90,"outputTokens":25,"costUsd":0.003}]
            """;

        var fromJsonReport = pricedBuilder.build(spec(1), List.of(t1));
        assertEquals(Boolean.TRUE, fromJsonReport.costKnown);
        assertEquals(1.0, fromJsonReport.costCoverage, 1e-9);
        assertEquals(0.007, fromJsonReport.simulatorCostUsd, 1e-9);
        assertEquals(0.019, fromJsonReport.totalCostUsd, 1e-9);

        var t2 = trial("c1", EvalEnums.TaskResult.SUCCESS);
        var usageWithSimCost = new EvalBodies.TrialUsage();
        usageWithSimCost.model = "gpt-5-mini";
        usageWithSimCost.inputTokens = 100;
        usageWithSimCost.outputTokens = 50;
        usageWithSimCost.judgeCostUsd = 0.002;
        usageWithSimCost.simulatorCostUsd = 0.006;
        t2.usageJson = JsonUtil.toJson(usageWithSimCost);
        t2.simulatorUsageJson = """
            [{"turnIndex":2,"model":"sim-priced","inputTokens":80,"outputTokens":20,"costUsd":0.006}]
            """;

        var noDoubleReport = pricedBuilder.build(spec(1), List.of(t2));
        assertEquals(Boolean.TRUE, noDoubleReport.costKnown);
        assertEquals(0.006, noDoubleReport.simulatorCostUsd, 1e-9);
        assertEquals(0.018, noDoubleReport.totalCostUsd, 1e-9);

        var t3 = trial("c2", EvalEnums.TaskResult.SUCCESS);
        t3.usageJson = usageJson("gpt-5-mini", 100, 50, 0.002);
        t3.simulatorUsageJson = """
            [{"turnIndex":2,"model":"sim-priced","inputTokens":80,"outputTokens":20,"costUsd":0.003},
             {"turnIndex":3,"model":"sim-unpriced","inputTokens":90,"outputTokens":25}]
            """;

        var incompleteReport = pricedBuilder.build(spec(1), List.of(t3));
        assertEquals(Boolean.FALSE, incompleteReport.costKnown);
        assertEquals(0.0, incompleteReport.costCoverage, 1e-9);
        assertEquals(0.003, incompleteReport.simulatorCostUsd, 1e-9);
    }

    private String usageJson(String model, int input, int output, Double judgeCost) {
        var usage = new EvalBodies.TrialUsage();
        usage.model = model;
        usage.inputTokens = input;
        usage.outputTokens = output;
        usage.judgeCostUsd = judgeCost;
        return JsonUtil.toJson(usage);
    }

    private String gradingJson(String graderId, String status, double score, Map<String, Double> metrics) {
        var item = new EvalBodies.GraderResult();
        item.graderId = graderId;
        item.required = Boolean.TRUE;
        item.status = status;
        item.score = score;
        item.verdict = "COMPLETED".equals(status) ? EvalEnums.Verdict.PASS.name() : null;
        item.metrics = new ArrayList<>();
        metrics.forEach((name, value) -> {
            var metric = new EvalBodies.MetricValue();
            metric.name = name;
            metric.value = value;
            item.metrics.add(metric);
        });
        var bundle = new EvalBodies.GradingBundle();
        bundle.results = List.of(item);
        return JsonUtil.toJson(bundle);
    }

    private EvalBodies.EvalSpecBody spec(int caseCount) {
        var spec = new EvalBodies.EvalSpecBody();
        spec.repetitions = 1;
        spec.caseIds = new ArrayList<>(caseCount);
        for (int i = 0; i < caseCount; i++) spec.caseIds.add("c" + i);
        return spec;
    }

    private EvalTrialEntity trial(String caseId, EvalEnums.TaskResult result) {
        var trial = new EvalTrialEntity();
        trial.caseId = caseId;
        trial.split = "DEV";
        trial.weight = 1.0;
        trial.taskResult = result;
        trial.executionResult = result == EvalEnums.TaskResult.UNMEASURED
            ? EvalEnums.ExecutionResult.PLATFORM_ERROR : EvalEnums.ExecutionResult.SUCCEEDED;
        trial.startedAt = ZonedDateTime.now().minusSeconds(2);
        trial.completedAt = ZonedDateTime.now();
        return trial;
    }
}
