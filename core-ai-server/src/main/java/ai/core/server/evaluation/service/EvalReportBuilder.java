package ai.core.server.evaluation.service;

import ai.core.server.evaluation.domain.EvalBodies;
import ai.core.server.evaluation.domain.EvalEnums;
import ai.core.server.evaluation.domain.EvalTrialEntity;
import ai.core.server.trace.service.ModelPricingService;
import ai.core.utils.JsonUtil;
import com.fasterxml.jackson.core.type.TypeReference;
import core.framework.inject.Inject;

import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Builds dataset reports from durable trials with full denominator accounting, continuous grader
 * score statistics, metric summaries, and model pricing cost estimates.
 *
 * @author stephen
 */
public class EvalReportBuilder {
    private static final TypeReference<List<EvalBodies.JudgeUsage>> JUDGE_USAGE_LIST = new TypeReference<>() {
    };

    @Inject
    ModelPricingService modelPricingService;

    public void setModelPricingService(ModelPricingService modelPricingService) {
        this.modelPricingService = modelPricingService;
    }

    public EvalBodies.RunReport build(EvalBodies.EvalSpecBody spec, List<EvalTrialEntity> trials) {
        var state = new BuilderState(spec, modelPricingService);
        for (var trial : trials) state.add(trial);
        return state.report();
    }

    private static class BuilderState {
        private final EvalBodies.EvalSpecBody spec;
        private final ModelPricingService pricingService;
        private final Map<String, CaseAccumulator> caseMap = new LinkedHashMap<>();
        private final Map<String, GraderAccumulator> graderMap = new LinkedHashMap<>();
        private final List<Long> durations = new ArrayList<>();
        private int success;
        private int failure;
        private int unmeasured;
        private double totalWeight;
        private double successWeight;
        private double measuredFailWeight;
        private int inputTokens;
        private int outputTokens;
        private int executedTrials;
        private int costResolvedTrials;
        private double targetCostUsd;
        private double judgeCostUsd;
        private double simulatorCostUsd;
        private boolean anyTargetCost;
        private boolean anyJudgeCost;
        private boolean anySimulatorCost;

        BuilderState(EvalBodies.EvalSpecBody spec, ModelPricingService pricingService) {
            this.spec = spec;
            this.pricingService = pricingService;
        }

        void add(EvalTrialEntity trial) {
            countTask(trial);
            var repetitions = spec == null || spec.repetitions == null ? 1 : Math.max(spec.repetitions, 1);
            double trialWeight = (trial.weight == null ? 1.0 : trial.weight) / repetitions;
            totalWeight += trialWeight;
            if (trial.taskResult == EvalEnums.TaskResult.SUCCESS) successWeight += trialWeight;
            if (trial.taskResult == EvalEnums.TaskResult.FAILURE) measuredFailWeight += trialWeight;
            caseMap.computeIfAbsent(trial.caseId, key -> new CaseAccumulator(key, trial.weight, trial.split)).add(trial);
            if (trial.startedAt != null && trial.completedAt != null) {
                durations.add(Math.max(0, Duration.between(trial.startedAt, trial.completedAt).toMillis()));
            }
            addUsageAndCost(trial);
            addGraders(trial);
        }

        private void countTask(EvalTrialEntity trial) {
            if (trial.taskResult == EvalEnums.TaskResult.SUCCESS) success++;
            else if (trial.taskResult == EvalEnums.TaskResult.FAILURE) failure++;
            else unmeasured++;
        }

        private void addUsageAndCost(EvalTrialEntity trial) {
            var usage = parseUsage(trial.usageJson);
            if (usage != null) {
                if (usage.inputTokens != null) inputTokens += usage.inputTokens;
                if (usage.outputTokens != null) outputTokens += usage.outputTokens;
            }
            boolean executed = trial.executionResult == EvalEnums.ExecutionResult.SUCCEEDED
                || trial.executionResult == EvalEnums.ExecutionResult.AGENT_FAILED
                || trial.executionResult == EvalEnums.ExecutionResult.TIMEOUT;
            if (executed) executedTrials++;

            var targetCost = resolveTargetCost(trial, usage);
            if (targetCost != null) {
                targetCostUsd += targetCost;
                anyTargetCost = true;
            }
            var judgeOutcome = resolveJudgeCost(trial, usage);
            if (judgeOutcome.costUsd() != null) {
                judgeCostUsd += judgeOutcome.costUsd();
                anyJudgeCost = true;
            }
            if (usage != null && usage.simulatorCostUsd != null) {
                simulatorCostUsd += usage.simulatorCostUsd;
                anySimulatorCost = true;
            }
            if (executed && targetCost != null && judgeOutcome.complete()) {
                costResolvedTrials++;
            }
        }

        private Double resolveTargetCost(EvalTrialEntity trial, EvalBodies.TrialUsage usage) {
            if (usage == null) return null;
            if (usage.targetCostUsd != null) return usage.targetCostUsd;
            if (pricingService == null || usage.model == null || usage.model.isBlank()) return null;
            if (usage.inputTokens == null && usage.outputTokens == null) return null;
            var price = pricingService.resolve(usage.model, usage.resolvedModel, usage.providerId,
                toLong(usage.inputTokens), toLong(usage.outputTokens), toLong(usage.cachedInputTokens),
                trial.startedAt, null);
            return price.costUsd();
        }

        private JudgeCostOutcome resolveJudgeCost(EvalTrialEntity trial, EvalBodies.TrialUsage usage) {
            if (usage != null && usage.judgeCostUsd != null) {
                return new JudgeCostOutcome(usage.judgeCostUsd, true);
            }
            var usages = parseJudgeUsages(trial.judgeUsageJson);
            if (usages.isEmpty()) {
                boolean hasInput = usage != null && usage.judgeInputTokens != null && usage.judgeInputTokens > 0;
                boolean hasOutput = usage != null && usage.judgeOutputTokens != null && usage.judgeOutputTokens > 0;
                boolean hasUnpricedJudgeTokens = hasInput || hasOutput;
                return new JudgeCostOutcome(null, !hasUnpricedJudgeTokens);
            }
            double sum = 0.0;
            boolean any = false;
            boolean allResolved = true;
            for (var item : usages) {
                var itemCost = resolveOneJudgeCost(item, trial);
                if (itemCost != null) {
                    sum += itemCost;
                    any = true;
                } else {
                    allResolved = false;
                }
            }
            return new JudgeCostOutcome(any ? sum : null, allResolved);
        }

        private Double resolveOneJudgeCost(EvalBodies.JudgeUsage item, EvalTrialEntity trial) {
            if (item == null) return null;
            if (item.costUsd != null) return item.costUsd;
            if (pricingService == null || item.model == null || item.model.isBlank()) return null;
            if (item.inputTokens == null && item.outputTokens == null) return null;
            var price = pricingService.resolve(item.model, item.model, null,
                toLong(item.inputTokens), toLong(item.outputTokens), 0L, trial.completedAt, null);
            return price.costUsd();
        }

        private void addGraders(EvalTrialEntity trial) {
            if (trial.gradingJson == null || trial.gradingJson.isBlank()) return;
            EvalBodies.GradingBundle bundle;
            try {
                bundle = JsonUtil.fromJson(EvalBodies.GradingBundle.class, trial.gradingJson);
            } catch (RuntimeException e) {
                return;
            }
            if (bundle.results == null) return;
            for (var result : bundle.results) {
                if (result == null || result.graderId == null) continue;
                graderMap.computeIfAbsent(result.graderId, GraderAccumulator::new).add(result);
            }
        }

        EvalBodies.RunReport report() {
            var report = new EvalBodies.RunReport();
            report.plannedTrials = success + failure + unmeasured;
            report.success = success;
            report.failure = failure;
            report.unmeasured = unmeasured;
            report.notes = new ArrayList<>();
            report.inputTokens = inputTokens;
            report.outputTokens = outputTokens;
            report.targetCostUsd = anyTargetCost ? targetCostUsd : null;
            report.judgeCostUsd = anyJudgeCost ? judgeCostUsd : null;
            report.simulatorCostUsd = anySimulatorCost ? simulatorCostUsd : null;
            report.totalCostUsd = anyTargetCost || anyJudgeCost || anySimulatorCost
                ? targetCostUsd + judgeCostUsd + simulatorCostUsd : null;
            report.costCoverage = ratio(costResolvedTrials, executedTrials);
            report.costKnown = executedTrials > 0 && costResolvedTrials == executedTrials;
            report.successLowerBound = ratio(success, report.plannedTrials);
            report.successUpperBound = ratio(success + unmeasured, report.plannedTrials);
            report.measurementCoverage = ratio(success + failure, report.plannedTrials);
            report.measuredSuccessRate = ratio(success, success + failure);
            report.weightedSuccessLowerBound = totalWeight > 0 ? successWeight / totalWeight : null;
            report.weightedSuccessUpperBound = totalWeight > 0
                ? (successWeight + (totalWeight - successWeight - measuredFailWeight)) / totalWeight : null;
            report.cases = new ArrayList<>(caseMap.size());
            for (var accumulator : caseMap.values()) report.cases.add(accumulator.toReport());
            report.graders = new ArrayList<>(graderMap.size());
            for (var accumulator : graderMap.values()) report.graders.add(accumulator.toReport());
            report.p50DurationMs = percentile(durations, 50);
            report.p95DurationMs = percentile(durations, 95);
            addNotes(report);
            return report;
        }

        private void addNotes(EvalBodies.RunReport report) {
            if (report.unmeasured > 0) {
                report.notes.add("unmeasured trials keep their planned denominator; the success rate is an interval");
            }
            if (spec == null || spec.caseIds == null || report.plannedTrials
                != spec.caseIds.size() * Math.max(spec.repetitions == null ? 1 : spec.repetitions, 1)) {
                report.notes.add("trial count does not match the frozen plan; report is partial");
            }
            if (!Boolean.TRUE.equals(report.costKnown)) {
                report.notes.add("cost is partially known or unavailable for some trials; token usage is reported where available");
            }
        }

        private EvalBodies.TrialUsage parseUsage(String usageJson) {
            if (usageJson == null || usageJson.isBlank()) return null;
            try {
                return JsonUtil.fromJson(EvalBodies.TrialUsage.class, usageJson);
            } catch (RuntimeException e) {
                return null;
            }
        }

        private List<EvalBodies.JudgeUsage> parseJudgeUsages(String json) {
            if (json == null || json.isBlank()) return List.of();
            try {
                var parsed = JsonUtil.OBJECT_MAPPER.readValue(json, JUDGE_USAGE_LIST);
                return parsed == null ? List.of() : parsed;
            } catch (IOException | RuntimeException e) {
                return List.of();
            }
        }

        private Long toLong(Integer value) {
            return value == null ? 0L : (long) value;
        }

        private Double ratio(Integer numerator, Integer denominator) {
            if (denominator == null || denominator == 0) return null;
            return (double) numerator / denominator;
        }

        private Long percentile(List<Long> values, int percentile) {
            if (values.isEmpty()) return null;
            var sorted = new ArrayList<>(values);
            sorted.sort(Comparator.naturalOrder());
            int index = (int) Math.ceil(percentile / 100.0 * sorted.size()) - 1;
            return sorted.get(Math.clamp(index, 0, sorted.size() - 1));
        }
    }

    private record JudgeCostOutcome(Double costUsd, boolean complete) {
    }

    private static class CaseAccumulator {
        private final String caseId;
        private final Double weight;
        private final String split;
        private final List<EvalBodies.TrialSummary> trials = new ArrayList<>();
        private int success;
        private int failure;
        private int unmeasured;

        CaseAccumulator(String caseId, Double weight, String split) {
            this.caseId = caseId;
            this.weight = weight;
            this.split = split;
        }

        void add(EvalTrialEntity trial) {
            if (trial.taskResult == EvalEnums.TaskResult.SUCCESS) success++;
            else if (trial.taskResult == EvalEnums.TaskResult.FAILURE) failure++;
            else unmeasured++;
            var summary = new EvalBodies.TrialSummary();
            summary.repetitionIndex = trial.repetitionIndex;
            summary.executionResult = trial.executionResult == null ? null : trial.executionResult.name();
            summary.taskResult = trial.taskResult == null ? null : trial.taskResult.name();
            summary.durationMs = trial.startedAt != null && trial.completedAt != null
                ? Math.max(0, Duration.between(trial.startedAt, trial.completedAt).toMillis()) : null;
            if (trial.usageJson != null) {
                try {
                    var usage = JsonUtil.fromJson(EvalBodies.TrialUsage.class, trial.usageJson);
                    summary.inputTokens = usage.inputTokens;
                    summary.outputTokens = usage.outputTokens;
                } catch (RuntimeException ignored) {
                    summary.inputTokens = null;
                }
            }
            trials.add(summary);
        }

        EvalBodies.CaseReport toReport() {
            var report = new EvalBodies.CaseReport();
            report.caseId = caseId;
            report.split = split;
            report.weight = weight;
            report.success = success;
            report.failure = failure;
            report.unmeasured = unmeasured;
            report.successFraction = success + failure == 0 ? null : (double) success / (success + failure);
            report.anySuccess = success > 0 ? Boolean.TRUE : unmeasured > 0 ? null : Boolean.FALSE;
            report.allSuccess = failure > 0 ? Boolean.FALSE : unmeasured > 0 ? null : Boolean.TRUE;
            report.trials = trials;
            return report;
        }
    }

    private static class GraderAccumulator {
        private final String graderId;
        private final List<Double> scores = new ArrayList<>();
        private final Map<String, MetricAccumulator> metrics = new TreeMap<>();
        private Boolean required;
        private int applicable;
        private int completed;
        private int pass;
        private int fail;
        private int indeterminate;
        private int error;
        private int notRunTargetFailed;

        GraderAccumulator(String graderId) {
            this.graderId = graderId;
        }

        void add(EvalBodies.GraderResult result) {
            if (required == null) required = Boolean.TRUE.equals(result.required);
            applicable++;
            if (EvalEnums.GradingStatus.COMPLETED.name().equals(result.status)) {
                completed++;
                if (EvalEnums.Verdict.PASS.name().equals(result.verdict)) pass++;
                else if (EvalEnums.Verdict.FAIL.name().equals(result.verdict)) fail++;
                else if (EvalEnums.Verdict.INDETERMINATE.name().equals(result.verdict)) indeterminate++;
                if (result.score != null && Double.isFinite(result.score)) {
                    scores.add(result.score);
                }
                addMetrics(result.metrics);
            } else if (EvalEnums.GradingStatus.NOT_RUN_TARGET_FAILED.name().equals(result.status)) {
                notRunTargetFailed++;
            } else {
                error++;
            }
        }

        private void addMetrics(List<EvalBodies.MetricValue> values) {
            if (values == null) return;
            for (var item : values) {
                if (item == null || item.name == null || item.value == null || !Double.isFinite(item.value)) continue;
                metrics.computeIfAbsent(item.name, key -> new MetricAccumulator()).add(item.value);
            }
        }

        EvalBodies.GraderReport toReport() {
            var report = new EvalBodies.GraderReport();
            report.graderId = graderId;
            report.required = required;
            report.applicable = applicable;
            report.completed = completed;
            report.pass = pass;
            report.fail = fail;
            report.indeterminate = indeterminate;
            report.error = error;
            report.notRunTargetFailed = notRunTargetFailed;
            report.passRate = pass + fail == 0 ? null : (double) pass / (pass + fail);
            if (!scores.isEmpty()) {
                var sorted = new ArrayList<>(scores);
                sorted.sort(Comparator.naturalOrder());
                double sum = 0.0;
                for (var value : sorted) sum += value;
                report.meanScore = sum / sorted.size();
                report.minScore = sorted.getFirst();
                report.maxScore = sorted.getLast();
                int mid = sorted.size() / 2;
                report.p50Score = sorted.size() % 2 == 1
                    ? sorted.get(mid)
                    : (sorted.get(mid - 1) + sorted.get(mid)) / 2.0;
            }
            if (!metrics.isEmpty()) {
                report.metricSummaries = new ArrayList<>(metrics.size());
                for (var entry : metrics.entrySet()) {
                    var summary = new EvalBodies.MetricSummary();
                    summary.name = entry.getKey();
                    summary.count = entry.getValue().count;
                    summary.mean = entry.getValue().sum / entry.getValue().count;
                    report.metricSummaries.add(summary);
                }
            }
            return report;
        }
    }

    private static final class MetricAccumulator {
        private double sum;
        private int count;

        void add(double value) {
            sum += value;
            count++;
        }
    }
}
