package ai.core.server.evaluation.service;

import ai.core.server.evaluation.domain.EvalBodies;
import ai.core.server.evaluation.domain.EvalTrialEntity;
import ai.core.server.trace.service.ModelPricingService;
import ai.core.utils.JsonUtil;
import com.fasterxml.jackson.databind.JavaType;

import java.io.IOException;
import java.util.List;

/**
 * Resolves target, judge, and simulator trial costs without double-counting across usage fields.
 *
 * @author stephen
 */
final class EvalCostResolver {
    private static final JavaType JUDGE_USAGE_LIST_TYPE = JsonUtil.OBJECT_MAPPER.getTypeFactory()
        .constructCollectionType(List.class, EvalBodies.JudgeUsage.class);
    private static final JavaType SIMULATOR_USAGE_LIST_TYPE = JsonUtil.OBJECT_MAPPER.getTypeFactory()
        .constructCollectionType(List.class, EvalBodies.SimulatorUsage.class);

    static Double resolveTargetCost(ModelPricingService pricingService, EvalTrialEntity trial, EvalBodies.TrialUsage usage) {
        if (usage == null) return null;
        if (usage.targetCostUsd != null) return usage.targetCostUsd;
        if (pricingService == null || usage.model == null || usage.model.isBlank()) return null;
        if (usage.inputTokens == null && usage.outputTokens == null) return null;
        var price = pricingService.resolve(usage.model, usage.resolvedModel, usage.providerId,
            toLong(usage.inputTokens), toLong(usage.outputTokens), toLong(usage.cachedInputTokens),
            trial.startedAt, null);
        return price.costUsd();
    }

    static CostOutcome resolveJudgeCost(ModelPricingService pricingService, EvalTrialEntity trial, EvalBodies.TrialUsage usage) {
        if (usage != null && usage.judgeCostUsd != null) {
            return new CostOutcome(usage.judgeCostUsd, true);
        }
        var usages = parseJudgeUsages(trial.judgeUsageJson);
        if (usages.isEmpty()) {
            boolean hasInput = usage != null && usage.judgeInputTokens != null && usage.judgeInputTokens > 0;
            boolean hasOutput = usage != null && usage.judgeOutputTokens != null && usage.judgeOutputTokens > 0;
            return new CostOutcome(null, !hasInput && !hasOutput);
        }
        double sum = 0.0;
        boolean any = false;
        boolean allResolved = true;
        for (var item : usages) {
            var itemCost = resolveOneJudgeCost(pricingService, item, trial);
            if (itemCost != null) {
                sum += itemCost;
                any = true;
            } else {
                allResolved = false;
            }
        }
        return new CostOutcome(any ? sum : null, allResolved);
    }

    static CostOutcome resolveSimulatorCost(ModelPricingService pricingService, EvalTrialEntity trial, EvalBodies.TrialUsage usage) {
        if (usage != null && usage.simulatorCostUsd != null) {
            return new CostOutcome(usage.simulatorCostUsd, true);
        }
        var usages = parseSimulatorUsages(trial.simulatorUsageJson);
        if (usages.isEmpty()) {
            boolean hasInput = usage != null && usage.simulatorInputTokens != null && usage.simulatorInputTokens > 0;
            boolean hasOutput = usage != null && usage.simulatorOutputTokens != null && usage.simulatorOutputTokens > 0;
            return new CostOutcome(null, !hasInput && !hasOutput);
        }
        double sum = 0.0;
        boolean any = false;
        boolean allResolved = true;
        for (var item : usages) {
            var itemCost = resolveOneSimulatorCost(pricingService, item, trial);
            if (itemCost != null) {
                sum += itemCost;
                any = true;
            } else {
                allResolved = false;
            }
        }
        return new CostOutcome(any ? sum : null, allResolved);
    }

    private static Double resolveOneJudgeCost(ModelPricingService pricingService, EvalBodies.JudgeUsage item, EvalTrialEntity trial) {
        if (item == null) return null;
        if (item.costUsd != null) return item.costUsd;
        if (pricingService == null || item.model == null || item.model.isBlank()) return null;
        if (item.inputTokens == null && item.outputTokens == null) return null;
        var price = pricingService.resolve(item.model, item.model, null,
            toLong(item.inputTokens), toLong(item.outputTokens), 0L, trial.completedAt, null);
        return price.costUsd();
    }

    private static Double resolveOneSimulatorCost(ModelPricingService pricingService, EvalBodies.SimulatorUsage item,
                                                  EvalTrialEntity trial) {
        if (item == null) return null;
        if (item.costUsd != null) return item.costUsd;
        if (pricingService == null || item.model == null || item.model.isBlank()) return null;
        if (item.inputTokens == null && item.outputTokens == null) return null;
        var timestamp = trial.completedAt != null ? trial.completedAt : trial.startedAt;
        var price = pricingService.resolve(item.model, item.resolvedModel, item.providerId,
            toLong(item.inputTokens), toLong(item.outputTokens), toLong(item.cachedInputTokens),
            timestamp, null);
        return price.costUsd();
    }

    private static List<EvalBodies.JudgeUsage> parseJudgeUsages(String json) {
        if (json == null || json.isBlank()) return List.of();
        try {
            List<EvalBodies.JudgeUsage> parsed = JsonUtil.OBJECT_MAPPER.readValue(json, JUDGE_USAGE_LIST_TYPE);
            return parsed == null ? List.of() : parsed;
        } catch (IOException | RuntimeException e) {
            return List.of();
        }
    }

    private static List<EvalBodies.SimulatorUsage> parseSimulatorUsages(String json) {
        if (json == null || json.isBlank()) return List.of();
        try {
            List<EvalBodies.SimulatorUsage> parsed = JsonUtil.OBJECT_MAPPER.readValue(json, SIMULATOR_USAGE_LIST_TYPE);
            return parsed == null ? List.of() : parsed;
        } catch (IOException | RuntimeException e) {
            return List.of();
        }
    }

    private static Long toLong(Integer value) {
        return value == null ? 0L : (long) value;
    }

    private EvalCostResolver() {
    }

    record CostOutcome(Double costUsd, boolean complete) {
    }
}
