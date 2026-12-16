package ai.core.server.evaluation.service;

import ai.core.server.evaluation.domain.EvalBodies;
import ai.core.server.evaluation.domain.EvalEnums;
import ai.core.server.evaluation.domain.EvalTrialTurnEntity;
import ai.core.server.evaluation.simulator.SimulatorInput;
import ai.core.utils.JsonUtil;
import com.fasterxml.jackson.databind.JavaType;
import com.fasterxml.jackson.databind.JsonNode;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * Aggregates trajectories, target/simulator token usage, and artifacts across multi-turn trial slices.
 *
 * @author stephen
 */
final class EvalMultiTurnAggregator {
    private static final JavaType SIMULATOR_USAGE_LIST_TYPE = JsonUtil.OBJECT_MAPPER.getTypeFactory()
        .constructCollectionType(List.class, EvalBodies.SimulatorUsage.class);
    private static final int DEFAULT_MAX_USER_TURNS = 5;

    static EvalEnums.InputMode inputMode(EvalBodies.CaseBody caseBody) {
        if (caseBody == null || caseBody.input == null || caseBody.input.mode == null || caseBody.input.mode.isBlank()) {
            return EvalEnums.InputMode.SINGLE_TURN;
        }
        return EvalEnums.InputMode.valueOf(caseBody.input.mode);
    }

    static int maxAllowedUserTurns(EvalBodies.CaseBody caseBody) {
        var mode = inputMode(caseBody);
        if (mode == EvalEnums.InputMode.SCRIPTED_TURNS) {
            return caseBody.input.turns == null ? 0 : caseBody.input.turns.size();
        }
        if (mode == EvalEnums.InputMode.SIMULATED_SCENARIO) {
            var scenario = caseBody.input.scenario;
            return scenario == null || scenario.maxUserTurns == null ? DEFAULT_MAX_USER_TURNS : scenario.maxUserTurns;
        }
        return 1;
    }

    static String firstTurnUserMessage(EvalBodies.CaseBody caseBody) {
        if (caseBody == null || caseBody.input == null) return "";
        var mode = inputMode(caseBody);
        if (mode == EvalEnums.InputMode.SCRIPTED_TURNS) {
            return caseBody.input.turns == null || caseBody.input.turns.isEmpty() ? "" : caseBody.input.turns.getFirst();
        }
        if (mode == EvalEnums.InputMode.SIMULATED_SCENARIO) {
            return caseBody.input.scenario == null || caseBody.input.scenario.startingPrompt == null
                ? "" : caseBody.input.scenario.startingPrompt;
        }
        return caseBody.input.text == null ? "" : caseBody.input.text;
    }

    static String firstTurnUserSource(EvalEnums.InputMode mode) {
        if (mode == EvalEnums.InputMode.SCRIPTED_TURNS) return "SCRIPTED";
        if (mode == EvalEnums.InputMode.SIMULATED_SCENARIO) return "STARTING_PROMPT";
        return "SINGLE_TURN";
    }

    static List<SimulatorInput.TurnSummary> toSimulatorHistory(List<EvalTrialTurnEntity> turns) {
        if (turns == null || turns.isEmpty()) return List.of();
        var history = new ArrayList<SimulatorInput.TurnSummary>(turns.size());
        for (var turn : turns) {
            if (turn == null) continue;
            int idx = turn.turnIndex == null ? history.size() + 1 : turn.turnIndex;
            history.add(new SimulatorInput.TurnSummary(idx, turn.userMessage, turn.agentOutput));
        }
        return history;
    }

    static String appendSimulatorUsagesJson(String existingJson, List<EvalBodies.SimulatorUsage> added) {
        if (added == null || added.isEmpty()) return existingJson;
        var all = new ArrayList<>(parseSimulatorUsages(existingJson));
        all.addAll(added);
        return all.isEmpty() ? null : JsonUtil.toJson(all);
    }

    static String mergeArtifactsJson(String existingJson, String addedJson) {
        if (addedJson == null || addedJson.isBlank()) return existingJson;
        if (existingJson == null || existingJson.isBlank()) return addedJson;
        try {
            var existing = JsonUtil.OBJECT_MAPPER.readTree(existingJson);
            var added = JsonUtil.OBJECT_MAPPER.readTree(addedJson);
            if (!existing.isArray() || !added.isArray()) return addedJson;
            var merged = new ArrayList<JsonNode>(existing.size() + added.size());
            existing.forEach(merged::add);
            added.forEach(merged::add);
            return JsonUtil.OBJECT_MAPPER.writeValueAsString(merged);
        } catch (IOException | RuntimeException e) {
            return addedJson;
        }
    }

    static MergedTrialResult mergeTurns(List<EvalTrialTurnEntity> turns, String simulatorUsageJson, String snapshotModel) {
        var slices = new ArrayList<EvalTrajectoryExtractor.TurnSlice>();
        String finalOutput = null;
        if (turns != null) {
            for (var turn : turns) {
                if (turn == null) continue;
                int zeroBasedIndex = turn.turnIndex == null ? slices.size() : Math.max(0, turn.turnIndex - 1);
                var delta = parseTrajectory(turn.turnTraceJson);
                slices.add(new EvalTrajectoryExtractor.TurnSlice(
                    zeroBasedIndex, turn.agentRunId, delta == null ? null : delta.traceId, delta));
                finalOutput = turn.agentOutput;
            }
        }
        var mergedTrajectory = EvalTrajectoryExtractor.mergeTurns(slices);
        var traceJson = mergedTrajectory == null ? null : JsonUtil.toJson(mergedTrajectory);
        var turnCount = mergedTrajectory == null ? 0 : mergedTrajectory.turnCount;
        var mergedUsage = buildMergedUsage(turns, simulatorUsageJson, snapshotModel);
        var usageJson = mergedUsage == null ? null : JsonUtil.toJson(mergedUsage);
        return new MergedTrialResult(finalOutput, traceJson, turnCount, usageJson, simulatorUsageJson);
    }

    private static EvalBodies.TrialUsage buildMergedUsage(List<EvalTrialTurnEntity> turns, String simulatorUsageJson,
                                                          String snapshotModel) {
        var merged = new EvalBodies.TrialUsage();
        boolean anyField = mergeTargetUsages(turns, merged, snapshotModel);
        if (mergeSimulatorUsages(simulatorUsageJson, merged)) {
            anyField = true;
        }
        return anyField ? merged : null;
    }

    private static boolean mergeTargetUsages(List<EvalTrialTurnEntity> turns, EvalBodies.TrialUsage merged,
                                             String snapshotModel) {
        if (turns == null || turns.isEmpty()) return false;
        int inputSum = 0;
        int outputSum = 0;
        int cachedSum = 0;
        double targetCostSum = 0.0;
        boolean anyTarget = false;
        boolean anyCached = false;
        boolean allTargetCostsKnown = true;
        for (var turn : turns) {
            var usage = parseUsage(turn == null ? null : turn.usageJson);
            if (usage == null) continue;
            anyTarget = true;
            if (merged.model == null && usage.model != null && !usage.model.isBlank()) merged.model = usage.model;
            if (merged.resolvedModel == null && usage.resolvedModel != null) merged.resolvedModel = usage.resolvedModel;
            if (merged.providerId == null && usage.providerId != null) merged.providerId = usage.providerId;
            if (usage.inputTokens != null) inputSum += usage.inputTokens;
            if (usage.outputTokens != null) outputSum += usage.outputTokens;
            if (usage.cachedInputTokens != null) {
                cachedSum += usage.cachedInputTokens;
                anyCached = true;
            }
            if (usage.targetCostUsd != null) {
                targetCostSum += usage.targetCostUsd;
            } else {
                allTargetCostsKnown = false;
            }
        }
        if (!anyTarget) return false;
        if (merged.model == null && snapshotModel != null && !snapshotModel.isBlank()) {
            merged.model = snapshotModel;
        }
        merged.inputTokens = inputSum;
        merged.outputTokens = outputSum;
        if (anyCached) merged.cachedInputTokens = cachedSum;
        if (allTargetCostsKnown) merged.targetCostUsd = targetCostSum;
        return true;
    }

    private static boolean mergeSimulatorUsages(String simulatorUsageJson, EvalBodies.TrialUsage merged) {
        var usages = parseSimulatorUsages(simulatorUsageJson);
        if (usages.isEmpty()) return false;
        int inputSum = 0;
        int outputSum = 0;
        double costSum = 0.0;
        boolean allCostsKnown = true;
        for (var item : usages) {
            if (item == null) continue;
            if (item.inputTokens != null) inputSum += item.inputTokens;
            if (item.outputTokens != null) outputSum += item.outputTokens;
            if (item.costUsd != null) {
                costSum += item.costUsd;
            } else {
                allCostsKnown = false;
            }
        }
        merged.simulatorInputTokens = inputSum;
        merged.simulatorOutputTokens = outputSum;
        merged.simulatorCostUsd = allCostsKnown ? costSum : null;
        return true;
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

    private static EvalBodies.EvalTrajectory parseTrajectory(String json) {
        if (json == null || json.isBlank()) return null;
        try {
            return JsonUtil.fromJson(EvalBodies.EvalTrajectory.class, json);
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static EvalBodies.TrialUsage parseUsage(String json) {
        if (json == null || json.isBlank()) return null;
        try {
            return JsonUtil.fromJson(EvalBodies.TrialUsage.class, json);
        } catch (RuntimeException e) {
            return null;
        }
    }

    private EvalMultiTurnAggregator() {
    }

    record MergedTrialResult(String actualOutput, String traceJson, Integer turnCount,
                             String usageJson, String simulatorUsageJson) {
    }
}
