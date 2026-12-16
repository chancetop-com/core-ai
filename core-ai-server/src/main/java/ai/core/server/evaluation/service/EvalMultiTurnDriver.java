package ai.core.server.evaluation.service;

import ai.core.server.evaluation.domain.EvalBodies;
import ai.core.server.evaluation.domain.EvalEnums;
import ai.core.server.evaluation.domain.EvalRunEntity;
import ai.core.server.evaluation.domain.EvalTrialEntity;
import ai.core.server.evaluation.domain.EvalTrialTurnEntity;
import ai.core.server.evaluation.simulator.EvalSimulatorException;
import ai.core.server.evaluation.simulator.EvalUserSimulator;
import ai.core.server.evaluation.simulator.SimulatorInput;
import ai.core.server.evaluation.store.EvalRunStore;
import ai.core.utils.JsonUtil;

import java.time.Duration;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.UUID;

/**
 * Orchestrates multi-turn trial advancement, simulator invocation, and multi-turn reconciliation.
 *
 * @author stephen
 */
final class EvalMultiTurnDriver {
    static final long LEASE_GRACE_SECONDS = 15;
    static final long GRADING_WAIT_LEASE_SECONDS = 120;

    static EvalTrialExecutor.TurnTransition decideTurnTransition(EvalTrialExecutor.TurnTransitionInput input) {
        if (input.outcomeResult() != EvalEnums.ExecutionResult.SUCCEEDED) {
            return EvalTrialExecutor.TurnTransition.terminate(input.outcomeResult(), stopReasonForFailure(input.outcomeResult()));
        }
        if (input.runStatus() != EvalEnums.RunStatus.RUNNING) {
            boolean budget = input.runStatus() == EvalEnums.RunStatus.BUDGET_EXHAUSTED;
            return EvalTrialExecutor.TurnTransition.terminate(
                budget ? EvalEnums.ExecutionResult.NOT_EXECUTED : EvalEnums.ExecutionResult.CANCELLED,
                budget ? "BUDGET_EXHAUSTED" : "CANCELLED");
        }
        if (input.currentTurn() >= input.maxAllowedTurns()) {
            var stopReason = input.mode() == EvalEnums.InputMode.SCRIPTED_TURNS ? "SCRIPT_COMPLETED" : "MAX_USER_TURNS";
            return EvalTrialExecutor.TurnTransition.terminate(EvalEnums.ExecutionResult.SUCCEEDED, stopReason);
        }
        if (input.deadlineAt() != null && !input.now().isBefore(input.deadlineAt())) {
            return EvalTrialExecutor.TurnTransition.terminate(EvalEnums.ExecutionResult.TIMEOUT, "DEADLINE_EXCEEDED");
        }
        return EvalTrialExecutor.TurnTransition.awaitNextTurn();
    }

    static EvalTrialTurnEntity newTurnEntity(String trialId, int turnIndex, String userMessage, String userSource,
                                             String simulatorUsageJson, ZonedDateTime createdAt) {
        var turn = new EvalTrialTurnEntity();
        turn.id = UUID.randomUUID().toString();
        turn.trialId = trialId;
        turn.turnIndex = turnIndex;
        turn.userMessage = userMessage == null ? "" : userMessage;
        turn.userSource = userSource;
        turn.simulatorUsageJson = simulatorUsageJson;
        turn.createdAt = createdAt;
        return turn;
    }

    static int remainingSeconds(ZonedDateTime now, ZonedDateTime deadline, int maxSeconds) {
        if (deadline == null) return Math.max(1, maxSeconds);
        long diff = Duration.between(now, deadline).getSeconds();
        return (int) Math.clamp(diff, 1L, Math.max(1L, maxSeconds));
    }

    private static String stopReasonForFailure(EvalEnums.ExecutionResult result) {
        if (result == EvalEnums.ExecutionResult.TIMEOUT) return "DEADLINE_EXCEEDED";
        if (result == EvalEnums.ExecutionResult.CANCELLED) return "CANCELLED";
        return "AGENT_TERMINATED";
    }

    private final EvalTrialExecutor executor;

    EvalMultiTurnDriver(EvalTrialExecutor executor) {
        this.executor = executor;
    }

    void prepareAndStartNextTurn(EvalTrialEntity trial, EvalRunEntity run) {
        var now = ZonedDateTime.now();
        var deadline = trial.trialDeadlineAt != null ? trial.trialDeadlineAt : run.deadlineAt;
        var context = executor.loadContext(run, trial.caseId);
        int completedTurns = trial.completedUserTurns == null ? 0 : trial.completedUserTurns;
        int nextTurnIndex = completedTurns + 1;

        if (deadline != null && !now.isBefore(deadline)) {
            terminateMultiTurn(trial, new TerminalTurnParams(completedTurns, EvalEnums.ExecutionResult.TIMEOUT,
                "DEADLINE_EXCEEDED", "trial deadline exceeded before next turn", context.snapshot().model, now));
            return;
        }
        int remainingSec = remainingSeconds(now, deadline, context.spec().trialDeadlineSeconds);
        if (reattachExistingTurnIfPresent(trial, nextTurnIndex, trial.startedAt != null ? trial.startedAt : now, remainingSec, deadline)) {
            return;
        }
        var priorTurns = completedTurnsList(trial.id, completedTurns);
        var nextStep = resolveNextUserTurn(trial, run, context, priorTurns, nextTurnIndex, deadline);
        if (nextStep == null) return;
        dispatchNextTurn(trial, run, context, priorTurns, new NextTurnPlan(nextTurnIndex, nextStep, deadline));
    }

    void reconcileMultiTurnExecuting(EvalRunEntity run, EvalTrialEntity trial, EvalBodies.CaseBody caseBody,
                                     String snapshotModel, ZonedDateTime now) {
        var mode = EvalMultiTurnAggregator.inputMode(caseBody);
        int currentTurn = (trial.completedUserTurns == null ? 0 : trial.completedUserTurns) + 1;
        var polled = executor.gateway.poll(trial.agentRunId, currentTurn - 1);
        if (polled.isEmpty()) return;
        var outcome = polled.get();

        var turn = executor.runStore.getTrialTurn(trial.id, currentTurn).orElseGet(() ->
            newTurnEntity(trial.id, currentTurn, "", EvalMultiTurnAggregator.firstTurnUserSource(mode), null, now));
        populateTurnOutcome(turn, trial.agentRunId, outcome, snapshotModel, now);
        trial.artifactsJson = EvalMultiTurnAggregator.mergeArtifactsJson(trial.artifactsJson, outcome.artifactsJson());

        int maxAllowed = EvalMultiTurnAggregator.maxAllowedUserTurns(caseBody);
        var deadline = trial.trialDeadlineAt != null ? trial.trialDeadlineAt : run.deadlineAt;
        var transition = decideTurnTransition(new EvalTrialExecutor.TurnTransitionInput(
            mode, outcome.result(), run.status, currentTurn, maxAllowed, now, deadline));

        if (!transition.terminal()) {
            executor.runStore.recordTurnAndAwaitNext(turn, trial.id, trial.generation, currentTurn, deadline);
            return;
        }
        executor.runStore.upsertTrialTurn(turn);
        int completedTurns = outcome.result() == EvalEnums.ExecutionResult.SUCCEEDED ? currentTurn : Math.max(0, currentTurn - 1);
        var errorMessage = outcome.error();
        if (errorMessage == null && transition.executionResult() == EvalEnums.ExecutionResult.TIMEOUT) {
            errorMessage = "trial deadline exceeded";
        }
        terminateMultiTurn(trial, new TerminalTurnParams(completedTurns, transition.executionResult(),
            transition.stopReason(), errorMessage, snapshotModel, now));
    }

    boolean reattachExistingTurnIfPresent(EvalTrialEntity trial, int turnIndex, ZonedDateTime startedAt,
                                          int remainingSec, ZonedDateTime deadline) {
        var existing = executor.runStore.getTrialTurn(trial.id, turnIndex).orElse(null);
        if (existing == null || existing.agentRunId == null || existing.agentRunId.isBlank()) return false;
        var lease = ZonedDateTime.now().plusSeconds(remainingSec + LEASE_GRACE_SECONDS);
        executor.runStore.markTrialExecuting(trial.id, trial.generation,
            new EvalRunStore.TrialExecutionStart(existing.agentRunId, trial.dispatchToken, startedAt, lease, deadline));
        return true;
    }

    private NextTurnInput resolveNextUserTurn(EvalTrialEntity trial, EvalRunEntity run, EvalTrialExecutor.DispatchContext context,
                                              List<EvalTrialTurnEntity> priorTurns, int nextTurnIndex, ZonedDateTime deadline) {
        var mode = EvalMultiTurnAggregator.inputMode(context.caseBody());
        if (mode == EvalEnums.InputMode.SCRIPTED_TURNS) {
            return new NextTurnInput(context.caseBody().input.turns.get(nextTurnIndex - 1), "SCRIPTED", null);
        }
        return runSimulatorForNextTurn(trial, run, context, priorTurns, nextTurnIndex, deadline);
    }

    private void dispatchNextTurn(EvalTrialEntity trial, EvalRunEntity run, EvalTrialExecutor.DispatchContext context,
                                  List<EvalTrialTurnEntity> priorTurns, NextTurnPlan plan) {
        var now = ZonedDateTime.now();
        var deadline = plan.deadline();
        int nextTurnIndex = plan.nextTurnIndex();
        var nextStep = plan.nextStep();
        if (deadline != null && !now.isBefore(deadline)) {
            terminateMultiTurn(trial, new TerminalTurnParams(nextTurnIndex - 1, EvalEnums.ExecutionResult.TIMEOUT,
                "DEADLINE_EXCEEDED", "trial deadline exceeded after user simulator", context.snapshot().model, now));
            return;
        }
        int remainingSec = remainingSeconds(now, deadline, context.spec().trialDeadlineSeconds);
        var nextTurn = newTurnEntity(trial.id, nextTurnIndex, nextStep.message(), nextStep.userSource(),
            nextStep.turnSimulatorUsageJson(), now);
        executor.runStore.upsertTrialTurn(nextTurn);

        var dispatchToken = UUID.randomUUID().toString();
        var startedAt = trial.startedAt != null ? trial.startedAt : now;
        var lease = now.plusSeconds(remainingSec + LEASE_GRACE_SECONDS);
        if (!executor.runStore.markTrialExecuting(trial.id, trial.generation,
            new EvalRunStore.TrialExecutionStart(null, dispatchToken, startedAt, lease, deadline))) {
            return;
        }
        var request = buildNextTurnRequest(run, context, priorTurns, nextStep.message(), remainingSec);
        var agentRunId = executor.gateway.start(request);
        nextTurn.agentRunId = agentRunId;
        executor.runStore.upsertTrialTurn(nextTurn);
        if (!executor.runStore.attachAgentRun(trial.id, trial.generation, agentRunId)) {
            executor.gateway.cancel(agentRunId);
            return;
        }
        executor.updateLatestAttempt(trial.id, "DISPATCHED", "turn=" + nextTurnIndex, ZonedDateTime.now());
        executor.runStore.refreshRunCounts(trial.runId);
    }

    private EvalAgentRunGateway.DispatchRequest buildNextTurnRequest(EvalRunEntity run, EvalTrialExecutor.DispatchContext context,
                                                                     List<EvalTrialTurnEntity> priorTurns, String message,
                                                                     int remainingSec) {
        var variables = context.caseBody().input == null ? null : context.caseBody().input.variables;
        var historyJson = EvalConversationHistory.serializeTurns(priorTurns);
        return new EvalAgentRunGateway.DispatchRequest(context.snapshot(), run.actorId, message, variables,
            executor.effectiveClock(context.caseBody(), context.spec()), executor.buildMockConfigJson(context),
            historyJson, context.spec().trialMaxTurns, remainingSec);
    }

    private NextTurnInput runSimulatorForNextTurn(EvalTrialEntity trial, EvalRunEntity run,
                                                  EvalTrialExecutor.DispatchContext context,
                                                  List<EvalTrialTurnEntity> priorTurns, int nextTurnIndex,
                                                  ZonedDateTime deadline) {
        if (executor.userSimulator == null) {
            executor.failTrialWithPlatformError(trial, EvalUserSimulator.REASON_SIMULATOR_ERROR, "user simulator is unavailable");
            return null;
        }
        double temperature = context.spec().simulatorTemperature == null
            ? EvalUserSimulator.DEFAULT_TEMPERATURE : context.spec().simulatorTemperature;
        var simInput = SimulatorInput.fromScenario(context.caseBody().input.scenario, nextTurnIndex,
            EvalMultiTurnAggregator.toSimulatorHistory(priorTurns), context.spec().simulatorModel, temperature);
        try {
            var decision = executor.userSimulator.nextTurn(simInput, deadline, run.actorId);
            trial.simulatorUsageJson = EvalMultiTurnAggregator.appendSimulatorUsagesJson(
                trial.simulatorUsageJson, decision.usages());
            if (decision.isGoalReached() || decision.isAbort()) {
                handleSimulatorStop(trial, priorTurns, decision.isGoalReached(), decision.reason(),
                    decision.usages(), context.snapshot().model);
                return null;
            }
            executor.runStore.updateTrialSimulatorUsage(trial.id, trial.generation, trial.simulatorUsageJson);
            var turnUsageJson = decision.usages().isEmpty() ? null : JsonUtil.toJson(decision.usages());
            return new NextTurnInput(decision.message(), "SIMULATED", turnUsageJson);
        } catch (EvalSimulatorException e) {
            trial.simulatorUsageJson = EvalMultiTurnAggregator.appendSimulatorUsagesJson(
                trial.simulatorUsageJson, e.accumulatedUsages());
            var merged = EvalMultiTurnAggregator.mergeTurns(priorTurns, trial.simulatorUsageJson, context.snapshot().model);
            trial.actualOutput = merged.actualOutput();
            trial.traceJson = merged.traceJson();
            trial.turnCount = merged.turnCount();
            trial.usageJson = merged.usageJson();
            executor.failTrialWithPlatformError(trial, e.reasonCode, e.getMessage());
            return null;
        }
    }

    private void handleSimulatorStop(EvalTrialEntity trial, List<EvalTrialTurnEntity> priorTurns, boolean goalReached,
                                     String reason, List<EvalBodies.SimulatorUsage> stopUsages, String snapshotModel) {
        var now = ZonedDateTime.now();
        var signal = goalReached ? "GOAL_REACHED" : "ABORT";
        if (!priorTurns.isEmpty()) {
            var lastTurn = priorTurns.getLast();
            lastTurn.simulatorSignal = signal;
            lastTurn.simulatorReason = reason;
            if (stopUsages != null && !stopUsages.isEmpty()) {
                lastTurn.simulatorUsageJson = EvalMultiTurnAggregator.appendSimulatorUsagesJson(
                    lastTurn.simulatorUsageJson, stopUsages);
            }
            executor.runStore.upsertTrialTurn(lastTurn);
        }
        var abortError = goalReached ? null : (reason == null || reason.isBlank() ? "simulator aborted" : "simulator aborted: " + reason);
        var merged = EvalMultiTurnAggregator.mergeTurns(priorTurns, trial.simulatorUsageJson, snapshotModel);
        trial.actualOutput = merged.actualOutput();
        trial.traceJson = merged.traceJson();
        trial.turnCount = merged.turnCount();
        trial.usageJson = merged.usageJson();
        trial.simulatorUsageJson = merged.simulatorUsageJson();
        trial.executionResult = EvalEnums.ExecutionResult.SUCCEEDED;
        trial.conversationStopReason = signal;
        trial.error = executor.truncate(abortError, 8000);
        trial.leaseUntil = now.plusSeconds(GRADING_WAIT_LEASE_SECONDS);
        if (!executor.runStore.markTrialExecutionTerminal(trial)) return;
        executor.updateLatestAttempt(trial.id, "EXECUTION_TERMINAL", signal, now);
    }

    private void terminateMultiTurn(EvalTrialEntity trial, TerminalTurnParams params) {
        var turns = executor.runStore.listTrialTurns(trial.id);
        var merged = EvalMultiTurnAggregator.mergeTurns(turns, trial.simulatorUsageJson, params.snapshotModel());
        trial.actualOutput = merged.actualOutput();
        trial.traceJson = merged.traceJson();
        trial.turnCount = merged.turnCount();
        trial.completedUserTurns = params.completedUserTurns();
        trial.conversationStopReason = params.stopReason();
        trial.usageJson = merged.usageJson();
        trial.simulatorUsageJson = merged.simulatorUsageJson();
        trial.executionResult = params.executionResult();
        trial.error = executor.truncate(params.errorMessage(), 8000);
        trial.stopConfirmedAt = params.executionResult() == EvalEnums.ExecutionResult.TIMEOUT
            || params.executionResult() == EvalEnums.ExecutionResult.CANCELLED ? params.now() : null;
        trial.leaseUntil = params.now().plusSeconds(GRADING_WAIT_LEASE_SECONDS);
        if (!executor.runStore.markTrialExecutionTerminal(trial)) return;
        executor.updateLatestAttempt(trial.id, "EXECUTION_TERMINAL", params.executionResult().name(), params.now());
    }

    private void populateTurnOutcome(EvalTrialTurnEntity turn, String agentRunId, EvalAgentRunGateway.Outcome outcome,
                                     String snapshotModel, ZonedDateTime now) {
        turn.agentRunId = agentRunId;
        turn.executionResult = outcome.result();
        turn.agentOutput = outcome.output();
        turn.turnTraceJson = outcome.traceJson();
        turn.usageJson = executor.enrichUsageModel(outcome.usageJson(), snapshotModel);
        turn.error = executor.truncate(outcome.error(), 8000);
        turn.completedAt = now;
    }

    private List<EvalTrialTurnEntity> completedTurnsList(String trialId, int completedTurns) {
        return executor.runStore.listTrialTurns(trialId).stream()
            .filter(t -> t.turnIndex != null && t.turnIndex <= completedTurns)
            .toList();
    }

    private record NextTurnInput(String message, String userSource, String turnSimulatorUsageJson) {
    }

    private record NextTurnPlan(int nextTurnIndex, NextTurnInput nextStep, ZonedDateTime deadline) {
    }

    private record TerminalTurnParams(int completedUserTurns, EvalEnums.ExecutionResult executionResult,
                                      String stopReason, String errorMessage, String snapshotModel, ZonedDateTime now) {
    }
}
