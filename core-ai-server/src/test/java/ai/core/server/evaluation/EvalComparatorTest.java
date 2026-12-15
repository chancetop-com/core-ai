package ai.core.server.evaluation;

import ai.core.server.evaluation.domain.EvalBodies;
import ai.core.server.evaluation.domain.EvalEnums;
import ai.core.server.evaluation.domain.EvalRunEntity;
import ai.core.server.evaluation.domain.EvalTrialEntity;
import ai.core.server.evaluation.service.EvalComparator;
import ai.core.utils.JsonUtil;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * @author stephen
 */
class EvalComparatorTest {
    private final EvalComparator comparator = new EvalComparator();

    @Test
    void pairedCaseDeltaUsesPerCaseFractions() {
        var input = new EvalComparator.ComparisonInput(run(), run(), spec("suite"), spec("suite"),
            report(caseReport("c1", 2, 0), caseReport("c2", 1, 1)),
            report(caseReport("c1", 1, 1), caseReport("c2", 2, 0)), true, true, null, null, null, null);
        var result = comparator.compare(input);
        assertEquals(EvalEnums.ComparisonGrade.STRICT.name(), result.grade);
        assertEquals(2, result.pairedCases);
        assertEquals(1, result.candidateWins);
        assertEquals(1, result.baselineWins);
        assertEquals(0.0, result.meanDelta, 1e-9);
        assertEquals(2, result.cases.size());
    }

    @Test
    void changedGraderSuiteIsIncompatibleAndSkipsStatistics() {
        var input = new EvalComparator.ComparisonInput(run(), run(), spec("suite-a"), spec("suite-b"),
            report(caseReport("c1", 1, 1)), report(caseReport("c1", 2, 0)), true, true, null, null, null, null);
        var result = comparator.compare(input);
        assertEquals(EvalEnums.ComparisonGrade.INCOMPATIBLE.name(), result.grade);
        assertNull(result.statisticsVersion);
        assertNull(result.meanDelta);
    }

    @Test
    void computesPerGraderContinuousScoreDeltasAndFlagsJudgeRouteDrift() {
        var baseSuite = suiteWithRoute("rubric", "fp-route-v1");
        var candSuite = suiteWithRoute("rubric", "fp-route-v2");
        var baseTrials = List.of(
            gradedTrial("c1", "rubric", 0.50, "fp-route-v1"),
            gradedTrial("c2", "rubric", 0.80, "fp-route-v1"));
        var candTrials = List.of(
            gradedTrial("c1", "rubric", 1.00, "fp-route-v2"),
            gradedTrial("c2", "rubric", 0.60, "fp-route-v2"));

        var input = new EvalComparator.ComparisonInput(run(), run(), spec("suite"), spec("suite"),
            report(caseReport("c1", 1, 0), caseReport("c2", 1, 0)),
            report(caseReport("c1", 1, 0), caseReport("c2", 1, 0)),
            true, true, baseSuite, candSuite, baseTrials, candTrials);
        var result = comparator.compare(input);

        assertEquals(EvalEnums.ComparisonGrade.EXPLORATORY.name(), result.grade);
        assertTrue(result.differences.stream().anyMatch(msg -> msg.contains("judge route fingerprint changed")));
        assertNotNull(result.graderDeltas);
        assertEquals(1, result.graderDeltas.size());
        var delta = result.graderDeltas.get(0);
        assertEquals("rubric", delta.graderId);
        assertEquals(2, delta.pairedCases);
        assertEquals(0.65, delta.baselineMeanScore, 1e-9);
        assertEquals(0.80, delta.candidateMeanScore, 1e-9);
        assertEquals(0.15, delta.meanDelta, 1e-9);
        assertEquals(1, delta.regressions);
        assertTrue(delta.ciLow <= delta.ciHigh);
        assertFalse(result.differences.isEmpty());
    }

    private EvalRunEntity run() {
        var run = new EvalRunEntity();
        run.status = EvalEnums.RunStatus.COMPLETED;
        return run;
    }

    private EvalBodies.EvalSpecBody spec(String suiteId) {
        var spec = new EvalBodies.EvalSpecBody();
        spec.datasetRevisionId = "dataset";
        spec.datasetFingerprint = "dataset-hash";
        spec.graderSuiteId = suiteId;
        spec.profile = "OFFLINE_TEXT";
        spec.repetitions = 2;
        spec.agentConcurrency = 2;
        spec.trialDeadlineSeconds = 180;
        spec.trialMaxTurns = 30;
        spec.defaultEvaluationClock = "2026-11-21T00:00:00Z";
        spec.caseIds = List.of("c1", "c2");
        return spec;
    }

    private EvalBodies.GraderSuiteBody suiteWithRoute(String graderId, String routeFp) {
        var def = new EvalBodies.GraderDefinition();
        def.id = graderId;
        def.kind = EvalEnums.GraderKind.LLM_RUBRIC.name();
        def.expectedRouteFingerprint = routeFp;
        var suite = new EvalBodies.GraderSuiteBody();
        suite.graders = List.of(def);
        return suite;
    }

    private EvalTrialEntity gradedTrial(String caseId, String graderId, double score, String routeFp) {
        var trial = new EvalTrialEntity();
        trial.caseId = caseId;
        trial.weight = 1.0;
        var item = new EvalBodies.GraderResult();
        item.graderId = graderId;
        item.status = EvalEnums.GradingStatus.COMPLETED.name();
        item.score = score;
        item.verdict = score >= 0.5 ? EvalEnums.Verdict.PASS.name() : EvalEnums.Verdict.FAIL.name();
        item.judgeUsage = new EvalBodies.JudgeUsage();
        item.judgeUsage.routeFingerprint = routeFp;
        var bundle = new EvalBodies.GradingBundle();
        bundle.results = List.of(item);
        trial.gradingJson = JsonUtil.toJson(bundle);
        return trial;
    }

    private EvalBodies.RunReport report(EvalBodies.CaseReport... cases) {
        var report = new EvalBodies.RunReport();
        report.cases = List.of(cases);
        return report;
    }

    private EvalBodies.CaseReport caseReport(String caseId, int success, int failure) {
        var report = new EvalBodies.CaseReport();
        report.caseId = caseId;
        report.weight = 1.0;
        report.success = success;
        report.failure = failure;
        report.unmeasured = 0;
        return report;
    }
}
