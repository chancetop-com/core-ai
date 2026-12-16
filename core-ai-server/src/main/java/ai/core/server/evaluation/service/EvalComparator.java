package ai.core.server.evaluation.service;

import ai.core.server.evaluation.domain.EvalBodies;
import ai.core.server.evaluation.domain.EvalEnums;
import ai.core.server.evaluation.domain.EvalRunEntity;
import ai.core.server.evaluation.domain.EvalTrialEntity;
import ai.core.utils.JsonUtil;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.SplittableRandom;

/**
 * Paired case-level and per-grader continuous-score comparison with judge route drift checks.
 *
 * @author stephen
 */
public class EvalComparator {
    private static final String STATISTICS_VERSION = "paired-case-bootstrap/v1";
    private static final int BOOTSTRAP_ITERATIONS = 2000;
    private static final long BOOTSTRAP_SEED = 42L;
    private static final int CI_LOW_INDEX = 50;
    private static final int CI_HIGH_INDEX = 1950;

    public EvalBodies.ComparisonReport compare(ComparisonInput input) {
        var differences = differences(input.baselineSpec(), input.candidateSpec());
        appendJudgeRouteDifferences(input, differences);
        if (!input.baselinePinned() || !input.candidatePinned()) {
            differences.add("model version is not pinned by the provider; comparison is exploratory");
        }
        var report = new EvalBodies.ComparisonReport();
        report.differences = differences;
        report.grade = grade(input, differences);
        if (EvalEnums.ComparisonGrade.INCOMPATIBLE.name().equals(report.grade)) return report;
        report.statisticsVersion = STATISTICS_VERSION;
        var stats = collect(input.baselineReport(), input.candidateReport());
        report.pairedCases = stats.deltas.size();
        report.candidateWins = stats.wins;
        report.ties = stats.ties;
        report.baselineWins = stats.losses;
        report.meanDelta = weightedMean(stats.pairedDeltas, stats.pairedWeights);
        report.regressions = stats.regressions;
        report.newHardFailures = stats.newHardFailures;
        report.cases = stats.deltas;
        var limits = bootstrap(stats.pairedDeltas, stats.pairedWeights);
        report.ciLow = limits[0];
        report.ciHigh = limits[1];
        report.graderDeltas = computeGraderDeltas(input.baselineTrials(), input.candidateTrials());
        return report;
    }

    private String grade(ComparisonInput input, List<String> differences) {
        if (!sameDataset(input.baselineSpec(), input.candidateSpec())
            || !input.baselineSpec().graderSuiteId.equals(input.candidateSpec().graderSuiteId)) {
            return EvalEnums.ComparisonGrade.INCOMPATIBLE.name();
        }
        if (!differences.isEmpty()) return EvalEnums.ComparisonGrade.EXPLORATORY.name();
        if (input.baseline().status != EvalEnums.RunStatus.COMPLETED
            || input.candidate().status != EvalEnums.RunStatus.COMPLETED) {
            return EvalEnums.ComparisonGrade.EXPLORATORY.name();
        }
        return EvalEnums.ComparisonGrade.STRICT.name();
    }

    private void appendJudgeRouteDifferences(ComparisonInput input, List<String> differences) {
        var baselineRoutes = collectJudgeRoutes(input.baselineSuite(), input.baselineTrials());
        var candidateRoutes = collectJudgeRoutes(input.candidateSuite(), input.candidateTrials());
        var sharedGraders = new LinkedHashSet<>(baselineRoutes.keySet());
        sharedGraders.retainAll(candidateRoutes.keySet());
        for (var graderId : sharedGraders) {
            if (!Objects.equals(baselineRoutes.get(graderId), candidateRoutes.get(graderId))) {
                differences.add("judge route fingerprint changed for grader: " + graderId);
            }
        }
    }

    private Map<String, Set<String>> collectJudgeRoutes(EvalBodies.GraderSuiteBody suite, List<EvalTrialEntity> trials) {
        var routes = new LinkedHashMap<String, Set<String>>();
        if (suite != null && suite.graders != null) {
            for (var grader : suite.graders) {
                if (grader != null && grader.id != null && grader.expectedRouteFingerprint != null
                    && !grader.expectedRouteFingerprint.isBlank()) {
                    routes.computeIfAbsent(grader.id, key -> new LinkedHashSet<>()).add(grader.expectedRouteFingerprint);
                }
            }
        }
        if (trials != null) {
            for (var trial : trials) {
                collectTrialJudgeRoutes(trial, routes);
            }
        }
        return routes;
    }

    private void collectTrialJudgeRoutes(EvalTrialEntity trial, Map<String, Set<String>> routes) {
        if (trial == null || trial.gradingJson == null || trial.gradingJson.isBlank()) return;
        EvalBodies.GradingBundle bundle;
        try {
            bundle = JsonUtil.fromJson(EvalBodies.GradingBundle.class, trial.gradingJson);
        } catch (RuntimeException e) {
            return;
        }
        if (bundle.results == null) return;
        for (var result : bundle.results) {
            if (result != null && result.graderId != null && result.judgeUsage != null
                && result.judgeUsage.routeFingerprint != null && !result.judgeUsage.routeFingerprint.isBlank()) {
                routes.computeIfAbsent(result.graderId, key -> new LinkedHashSet<>()).add(result.judgeUsage.routeFingerprint);
            }
        }
    }

    private List<EvalBodies.GraderDelta> computeGraderDeltas(List<EvalTrialEntity> baselineTrials,
                                                             List<EvalTrialEntity> candidateTrials) {
        if (baselineTrials == null || candidateTrials == null || baselineTrials.isEmpty() || candidateTrials.isEmpty()) {
            return List.of();
        }
        var baselineScores = collectCaseGraderScores(baselineTrials);
        var candidateScores = collectCaseGraderScores(candidateTrials);
        var deltas = new ArrayList<EvalBodies.GraderDelta>();
        for (var entry : baselineScores.entrySet()) {
            var graderId = entry.getKey();
            var candByCase = candidateScores.get(graderId);
            if (candByCase == null) continue;
            var delta = buildGraderDelta(graderId, entry.getValue(), candByCase);
            if (delta != null) deltas.add(delta);
        }
        return deltas;
    }

    private EvalBodies.GraderDelta buildGraderDelta(String graderId, Map<String, CaseScoreSummary> baseByCase,
                                                    Map<String, CaseScoreSummary> candByCase) {
        var baseValues = new ArrayList<Double>();
        var candValues = new ArrayList<Double>();
        var diffValues = new ArrayList<Double>();
        var weights = new ArrayList<Double>();
        int regressions = 0;
        for (var entry : baseByCase.entrySet()) {
            var cand = candByCase.get(entry.getKey());
            if (cand == null) continue;
            double baseMean = entry.getValue().mean();
            double candMean = cand.mean();
            double diff = candMean - baseMean;
            double weight = entry.getValue().weight;
            baseValues.add(baseMean);
            candValues.add(candMean);
            diffValues.add(diff);
            weights.add(weight);
            if (diff < -1e-9) regressions++;
        }
        if (diffValues.isEmpty()) return null;
        var delta = new EvalBodies.GraderDelta();
        delta.graderId = graderId;
        delta.pairedCases = diffValues.size();
        delta.baselineMeanScore = weightedMean(baseValues, weights);
        delta.candidateMeanScore = weightedMean(candValues, weights);
        delta.meanDelta = weightedMean(diffValues, weights);
        var limits = bootstrap(diffValues, weights);
        delta.ciLow = limits[0];
        delta.ciHigh = limits[1];
        delta.regressions = regressions;
        return delta;
    }

    private Map<String, Map<String, CaseScoreSummary>> collectCaseGraderScores(List<EvalTrialEntity> trials) {
        var result = new LinkedHashMap<String, Map<String, CaseScoreSummary>>();
        for (var trial : trials) {
            if (trial == null || trial.caseId == null || trial.gradingJson == null || trial.gradingJson.isBlank()) continue;
            collectTrialGraderScores(trial, result);
        }
        return result;
    }

    private void collectTrialGraderScores(EvalTrialEntity trial, Map<String, Map<String, CaseScoreSummary>> result) {
        EvalBodies.GradingBundle bundle;
        try {
            bundle = JsonUtil.fromJson(EvalBodies.GradingBundle.class, trial.gradingJson);
        } catch (RuntimeException e) {
            return;
        }
        if (bundle.results == null) return;
        double weight = trial.weight == null ? 1.0 : trial.weight;
        for (var item : bundle.results) {
            if (item == null || item.graderId == null || item.score == null || !Double.isFinite(item.score)) continue;
            if (!EvalEnums.GradingStatus.COMPLETED.name().equals(item.status)) continue;
            result.computeIfAbsent(item.graderId, key -> new LinkedHashMap<>())
                .computeIfAbsent(trial.caseId, key -> new CaseScoreSummary(weight))
                .add(item.score);
        }
    }

    private DeltaStats collect(EvalBodies.RunReport baselineReport, EvalBodies.RunReport candidateReport) {
        var stats = new DeltaStats();
        var baselineCases = byCase(baselineReport);
        var candidateCases = byCase(candidateReport);
        for (var entry : baselineCases.entrySet()) {
            var candidateCase = candidateCases.get(entry.getKey());
            if (candidateCase == null) continue;
            var delta = new EvalBodies.CaseDelta();
            delta.caseId = entry.getKey();
            delta.baselineSuccessFraction = fraction(entry.getValue());
            delta.candidateSuccessFraction = fraction(candidateCase);
            if (delta.baselineSuccessFraction == null || delta.candidateSuccessFraction == null) continue;
            delta.delta = delta.candidateSuccessFraction - delta.baselineSuccessFraction;
            stats.add(delta, entry.getValue().weight == null ? 1.0 : entry.getValue().weight);
        }
        return stats;
    }

    private List<String> differences(EvalBodies.EvalSpecBody baseline, EvalBodies.EvalSpecBody candidate) {
        var differences = new ArrayList<String>();
        if (!sameDataset(baseline, candidate)) differences.add("dataset revision changed");
        if (!baseline.graderSuiteId.equals(candidate.graderSuiteId)) differences.add("grader suite changed");
        if (!baseline.profile.equals(candidate.profile)) differences.add("profile changed");
        if (!baseline.repetitions.equals(candidate.repetitions)) differences.add("repetitions changed");
        if (!baseline.agentConcurrency.equals(candidate.agentConcurrency)) differences.add("agent concurrency changed");
        if (!baseline.trialDeadlineSeconds.equals(candidate.trialDeadlineSeconds)) differences.add("trial deadline changed");
        if (!baseline.trialMaxTurns.equals(candidate.trialMaxTurns)) differences.add("trial max turns changed");
        if (!baseline.defaultEvaluationClock.equals(candidate.defaultEvaluationClock)) differences.add("evaluation clock changed");
        if (!Objects.equals(baseline.simulatorModel, candidate.simulatorModel)) differences.add("simulator model changed");
        if (!Objects.equals(baseline.simulatorTemperature, candidate.simulatorTemperature)) {
            differences.add("simulator temperature changed");
        }
        return differences;
    }

    private boolean sameDataset(EvalBodies.EvalSpecBody baseline, EvalBodies.EvalSpecBody candidate) {
        if (baseline.datasetFingerprint != null && candidate.datasetFingerprint != null) {
            return baseline.datasetFingerprint.equals(candidate.datasetFingerprint);
        }
        return baseline.datasetRevisionId.equals(candidate.datasetRevisionId);
    }

    private Map<String, EvalBodies.CaseReport> byCase(EvalBodies.RunReport report) {
        var map = new LinkedHashMap<String, EvalBodies.CaseReport>();
        if (report.cases == null) return map;
        for (var item : report.cases) if (item.caseId != null) map.put(item.caseId, item);
        return map;
    }

    private Double fraction(EvalBodies.CaseReport report) {
        if (report.success == null || report.failure == null) return null;
        var measured = report.success + report.failure;
        return measured == 0 ? null : (double) report.success / measured;
    }

    private Double weightedMean(List<Double> values, List<Double> weights) {
        double weightSum = 0;
        double valueSum = 0;
        var weightIterator = weights.iterator();
        for (var value : values) {
            var weight = weightIterator.next();
            weightSum += weight;
            valueSum += value * weight;
        }
        return weightSum == 0 ? null : valueSum / weightSum;
    }

    @SuppressWarnings("PMD.ForLoopCanBeForeach")
    private double[] bootstrap(List<Double> values, List<Double> weights) {
        if (values.isEmpty()) return new double[]{0, 0};
        var random = new SplittableRandom(BOOTSTRAP_SEED);
        var means = new double[BOOTSTRAP_ITERATIONS];
        for (var i = 0; i < BOOTSTRAP_ITERATIONS; i++) {
            double weightSum = 0;
            double valueSum = 0;
            for (var j = 0; j < values.size(); j++) {
                var index = random.nextInt(values.size());
                weightSum += weights.get(index);
                valueSum += values.get(index) * weights.get(index);
            }
            means[i] = weightSum == 0 ? 0 : valueSum / weightSum;
        }
        Arrays.sort(means);
        return new double[]{means[CI_LOW_INDEX], means[CI_HIGH_INDEX]};
    }

    public record ComparisonInput(EvalRunEntity baseline, EvalRunEntity candidate,
                                  EvalBodies.EvalSpecBody baselineSpec, EvalBodies.EvalSpecBody candidateSpec,
                                  EvalBodies.RunReport baselineReport, EvalBodies.RunReport candidateReport,
                                  boolean baselinePinned, boolean candidatePinned,
                                  EvalBodies.GraderSuiteBody baselineSuite, EvalBodies.GraderSuiteBody candidateSuite,
                                  List<EvalTrialEntity> baselineTrials, List<EvalTrialEntity> candidateTrials) {
    }

    private static final class CaseScoreSummary {
        private final double weight;
        private double sum;
        private int count;

        CaseScoreSummary(double weight) {
            this.weight = weight;
        }

        void add(double score) {
            sum += score;
            count++;
        }

        double mean() {
            return sum / count;
        }
    }

    private static final class DeltaStats {
        private final List<EvalBodies.CaseDelta> deltas = new ArrayList<>();
        private final List<Double> pairedWeights = new ArrayList<>();
        private final List<Double> pairedDeltas = new ArrayList<>();
        private int wins;
        private int ties;
        private int losses;
        private int regressions;
        private int newHardFailures;

        void add(EvalBodies.CaseDelta delta, double weight) {
            deltas.add(delta);
            pairedWeights.add(weight);
            pairedDeltas.add(delta.delta);
            if (delta.delta > 1e-9) wins++;
            else if (delta.delta < -1e-9) losses++;
            else ties++;
            if (delta.baselineSuccessFraction >= 1.0 && delta.candidateSuccessFraction < 1.0) regressions++;
            if (delta.baselineSuccessFraction > 0 && delta.candidateSuccessFraction <= 0) newHardFailures++;
        }
    }
}
