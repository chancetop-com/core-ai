package ai.core.server.evaluation.service;

import ai.core.server.evaluation.domain.EvalAttemptEntity;
import ai.core.server.evaluation.domain.EvalBodies;
import ai.core.server.evaluation.domain.EvalCaseEntity;
import ai.core.server.evaluation.domain.EvalEnums;
import ai.core.server.evaluation.domain.EvalRunEntity;
import ai.core.server.evaluation.domain.EvalTrialEntity;
import ai.core.server.evaluation.domain.EvalTrialTurnEntity;
import ai.core.server.evaluation.simulator.EvalUserSimulator;
import ai.core.server.evaluation.store.EvalRunStore;
import ai.core.server.evaluation.store.EvaluationStore;
import ai.core.utils.JsonUtil;
import core.framework.inject.Inject;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.ZonedDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.UUID;

/**
 * Dispatches leased trials and subsequent multi-turn steps to the native Agent runtime without
 * blocking worker threads, and reconciles completed AgentRuns into either the next turn or
 * execution-terminal trials.
 *
 * @author stephen
 */
public class EvalTrialExecutor {
    private static final Logger LOGGER = LoggerFactory.getLogger(EvalTrialExecutor.class);

    static TurnTransition decideTurnTransition(TurnTransitionInput input) {
        return EvalMultiTurnDriver.decideTurnTransition(input);
    }

    private EvalMultiTurnDriver multiTurnDriver;

    @Inject
    EvalRunStore runStore;
    @Inject
    EvaluationStore evaluationStore;
    @Inject
    EvalAgentRunGateway gateway;
    @Inject
    EvalRunService runService;
    @Inject
    EvalUserSimulator userSimulator;

    public void setRunStore(EvalRunStore runStore) {
        this.runStore = runStore;
    }

    public void setEvaluationStore(EvaluationStore evaluationStore) {
        this.evaluationStore = evaluationStore;
    }

    public void setGateway(EvalAgentRunGateway gateway) {
        this.gateway = gateway;
    }

    public void setRunService(EvalRunService runService) {
        this.runService = runService;
    }

    public void setUserSimulator(EvalUserSimulator userSimulator) {
        this.userSimulator = userSimulator;
    }

    public void dispatch(String trialId, String owner) {
        var trial = runStore.getTrial(trialId).orElse(null);
        if (trial == null || trial.status != EvalEnums.TrialStatus.LEASED || !owner.equals(trial.owner)) return;
        var run = runStore.getRun(trial.runId).orElse(null);
        if (run == null) return;
        var attempt = startAttempt(trial);
        try {
            if (!executable(run)) {
                finishWithoutExecution(trial, attempt, run);
                return;
            }
            prepareAndStart(trial, run, attempt);
        } catch (RuntimeException e) {
            failDispatch(trial, attempt, e);
        }
    }

    public void advanceNextTurn(String trialId, String owner) {
        var trial = runStore.getTrial(trialId).orElse(null);
        if (trial == null || trial.status != EvalEnums.TrialStatus.PREPARING || !owner.equals(trial.owner)) return;
        var run = runStore.getRun(trial.runId).orElse(null);
        if (run == null) return;
        try {
            if (!executable(run)) {
                finishNextTurnWithoutExecution(trial, run);
                return;
            }
            multiTurnDriver().prepareAndStartNextTurn(trial, run);
        } catch (RuntimeException e) {
            failTrialWithPlatformError(trial, EvalUserSimulator.REASON_SIMULATOR_ERROR, e.getMessage());
        }
    }

    public void reconcileExecuting(EvalRunEntity run, ZonedDateTime now) {
        var snapshotModel = loadSnapshotModel(run.snapshotId);
        var spec = loadSpec(run.specId);
        var caseCache = new HashMap<String, EvalBodies.CaseBody>();
        for (var trial : runStore.listTrialsByStatus(run.id, EvalEnums.TrialStatus.EXECUTING, 100)) {
            if (trial.agentRunId == null || trial.agentRunId.isBlank()) continue;
            var caseBody = spec == null ? null : caseCache.computeIfAbsent(trial.caseId, id -> loadCaseBody(spec, id));
            if (EvalMultiTurnAggregator.inputMode(caseBody) == EvalEnums.InputMode.SINGLE_TURN) {
                var polled = gateway.poll(trial.agentRunId);
                if (polled.isEmpty()) continue;
                applyOutcome(trial, polled.get(), snapshotModel, now);
            } else {
                multiTurnDriver().reconcileMultiTurnExecuting(run, trial, caseBody, snapshotModel, now);
            }
        }
    }

    private void prepareAndStart(EvalTrialEntity trial, EvalRunEntity run, EvalAttemptEntity attempt) {
        if (!runStore.markTrialStatus(trial.id, trial.generation, EvalEnums.TrialStatus.PREPARING.name())) return;
        var context = loadContext(run, trial.caseId);
        var mode = EvalMultiTurnAggregator.inputMode(context.caseBody());
        var startedAt = ZonedDateTime.now();
        var deadline = min(run.deadlineAt, startedAt.plusSeconds(context.spec().trialDeadlineSeconds));
        int remainingSec = EvalMultiTurnDriver.remainingSeconds(startedAt, deadline, context.spec().trialDeadlineSeconds);
        if (mode != EvalEnums.InputMode.SINGLE_TURN
            && multiTurnDriver().reattachExistingTurnIfPresent(trial, 1, startedAt, remainingSec, deadline)) {
            return;
        }
        var dispatchToken = UUID.randomUUID().toString();
        var lease = startedAt.plusSeconds(remainingSec + EvalMultiTurnDriver.LEASE_GRACE_SECONDS);
        if (!runStore.markTrialExecuting(trial.id, trial.generation,
            new EvalRunStore.TrialExecutionStart(null, dispatchToken, startedAt, lease, deadline))) {
            return;
        }
        var input = EvalMultiTurnAggregator.firstTurnUserMessage(context.caseBody());
        EvalTrialTurnEntity turnOne = null;
        if (mode != EvalEnums.InputMode.SINGLE_TURN) {
            turnOne = EvalMultiTurnDriver.newTurnEntity(trial.id, 1, input,
                EvalMultiTurnAggregator.firstTurnUserSource(mode), null, startedAt);
            runStore.upsertTrialTurn(turnOne);
        }
        var variables = context.caseBody().input == null ? null : context.caseBody().input.variables;
        var request = new EvalAgentRunGateway.DispatchRequest(context.snapshot(), run.actorId, input, variables,
            effectiveClock(context.caseBody(), context.spec()), buildMockConfigJson(context), null,
            context.spec().trialMaxTurns, remainingSec);
        var agentRunId = gateway.start(request);
        trial.agentRunId = agentRunId;
        if (turnOne != null) {
            turnOne.agentRunId = agentRunId;
            runStore.upsertTrialTurn(turnOne);
        }
        finishTurnOneDispatch(trial, attempt, agentRunId, dispatchToken);
    }

    private void finishTurnOneDispatch(EvalTrialEntity trial, EvalAttemptEntity attempt, String agentRunId, String dispatchToken) {
        if (!runStore.attachAgentRun(trial.id, trial.generation, agentRunId)) {
            gateway.cancel(agentRunId);
            attempt.status = "STALE";
            attempt.updatedAt = ZonedDateTime.now();
            runStore.updateAttempt(attempt);
            return;
        }
        attempt.agentRunId = agentRunId;
        attempt.dispatchToken = dispatchToken;
        attempt.status = "DISPATCHED";
        attempt.updatedAt = ZonedDateTime.now();
        runStore.updateAttempt(attempt);
        runStore.refreshRunCounts(trial.runId);
    }

    private void applyOutcome(EvalTrialEntity trial, EvalAgentRunGateway.Outcome outcome, String snapshotModel, ZonedDateTime now) {
        trial.actualOutput = outcome.output();
        trial.traceJson = outcome.traceJson();
        trial.turnCount = extractTurnCount(outcome.traceJson());
        trial.artifactsJson = outcome.artifactsJson();
        trial.usageJson = enrichUsageModel(outcome.usageJson(), snapshotModel);
        trial.executionResult = outcome.result();
        trial.error = truncate(outcome.error(), 8000);
        trial.stopConfirmedAt = outcome.result() == EvalEnums.ExecutionResult.TIMEOUT
            || outcome.result() == EvalEnums.ExecutionResult.CANCELLED ? now : null;
        trial.leaseUntil = now.plusSeconds(EvalMultiTurnDriver.GRADING_WAIT_LEASE_SECONDS);
        if (!runStore.markTrialExecutionTerminal(trial)) return;
        updateLatestAttempt(trial.id, "EXECUTION_TERMINAL", outcome.result().name(), now);
    }

    String buildMockConfigJson(DispatchContext context) {
        if (!EvalEnums.Profile.MOCK_TOOLS.name().equals(context.spec().profile)) return null;
        var config = new EvalMockToolProvider.RuntimeConfig();
        config.declaredTools = context.snapshot().declaredTools;
        var env = context.caseBody().environment;
        config.mockResponses = env == null ? null : env.mockResponses;
        config.strictMock = env == null || !Boolean.FALSE.equals(env.strictMock);
        return JsonUtil.toJson(config);
    }

    String enrichUsageModel(String usageJson, String snapshotModel) {
        if (usageJson == null || snapshotModel == null || usageJson.isBlank() || snapshotModel.isBlank()) {
            return usageJson;
        }
        try {
            var usage = JsonUtil.fromJson(EvalBodies.TrialUsage.class, usageJson);
            if (usage.model == null || usage.model.isBlank()) {
                usage.model = snapshotModel;
            }
            return JsonUtil.toJson(usage);
        } catch (RuntimeException e) {
            return usageJson;
        }
    }

    DispatchContext loadContext(EvalRunEntity run, String caseId) {
        var specEntity = evaluationStore.getSpecById(run.specId).orElseThrow();
        var spec = JsonUtil.fromJson(EvalBodies.EvalSpecBody.class, specEntity.bodyJson);
        var snapshotEntity = evaluationStore.getSnapshot(run.snapshotId).orElseThrow();
        var snapshot = JsonUtil.fromJson(EvalBodies.CandidateSnapshotBody.class, snapshotEntity.snapshotJson);
        var evalCase = findCase(spec, caseId);
        var caseBody = JsonUtil.fromJson(EvalBodies.CaseBody.class, evalCase.bodyJson);
        return new DispatchContext(spec, snapshot, caseBody);
    }

    String effectiveClock(EvalBodies.CaseBody caseBody, EvalBodies.EvalSpecBody spec) {
        if (caseBody.environment != null && caseBody.environment.clock != null && !caseBody.environment.clock.isBlank()) {
            return caseBody.environment.clock;
        }
        return spec.defaultEvaluationClock;
    }

    void failTrialWithPlatformError(EvalTrialEntity trial, String stopReason, String message) {
        LOGGER.error("evaluation multi-turn trial failed, trialId={}, reason={}, error={}", trial.id, stopReason, message);
        trial.status = EvalEnums.TrialStatus.FINAL;
        trial.executionResult = EvalEnums.ExecutionResult.PLATFORM_ERROR;
        trial.taskResult = EvalEnums.TaskResult.UNMEASURED;
        trial.conversationStopReason = stopReason;
        trial.error = truncate(message, 8000);
        trial.completedAt = ZonedDateTime.now();
        runStore.completeTrial(trial);
        updateLatestAttempt(trial.id, "ERROR", truncate(message, 2000), trial.completedAt);
        runStore.refreshRunCounts(trial.runId);
        runService.finalizeIfDone(trial.runId);
    }

    void updateLatestAttempt(String trialId, String status, String detail, ZonedDateTime now) {
        var attempts = runStore.listAttempts(trialId);
        if (attempts.isEmpty()) return;
        var latest = attempts.getLast();
        latest.status = status;
        latest.detail = detail;
        latest.updatedAt = now;
        runStore.updateAttempt(latest);
    }

    String truncate(String value, int max) {
        if (value == null) return null;
        return value.length() <= max ? value : value.substring(0, max);
    }

    private EvalMultiTurnDriver multiTurnDriver() {
        if (multiTurnDriver == null) multiTurnDriver = new EvalMultiTurnDriver(this);
        return multiTurnDriver;
    }

    private EvalBodies.EvalSpecBody loadSpec(String specId) {
        if (specId == null || specId.isBlank()) return null;
        return evaluationStore.getSpecById(specId)
            .map(entity -> JsonUtil.fromJson(EvalBodies.EvalSpecBody.class, entity.bodyJson))
            .orElse(null);
    }

    private EvalBodies.CaseBody loadCaseBody(EvalBodies.EvalSpecBody spec, String caseId) {
        var cases = evaluationStore.listCasesByIds(spec.datasetRevisionId, List.of(caseId));
        if (cases.isEmpty()) return null;
        return JsonUtil.fromJson(EvalBodies.CaseBody.class, cases.getFirst().bodyJson);
    }

    private String loadSnapshotModel(String snapshotId) {
        if (snapshotId == null || snapshotId.isBlank()) return null;
        return evaluationStore.getSnapshot(snapshotId)
            .map(entity -> JsonUtil.fromJson(EvalBodies.CandidateSnapshotBody.class, entity.snapshotJson).model)
            .orElse(null);
    }

    private Integer extractTurnCount(String traceJson) {
        if (traceJson == null || traceJson.isBlank()) return null;
        try {
            var trajectory = JsonUtil.fromJson(EvalBodies.EvalTrajectory.class, traceJson);
            return trajectory == null ? null : trajectory.turnCount;
        } catch (RuntimeException e) {
            return null;
        }
    }

    private boolean executable(EvalRunEntity run) {
        return run.status == EvalEnums.RunStatus.RUNNING && !ZonedDateTime.now().isAfter(run.deadlineAt);
    }

    private void finishNextTurnWithoutExecution(EvalTrialEntity trial, EvalRunEntity run) {
        boolean budget = run.status == EvalEnums.RunStatus.BUDGET_EXHAUSTED;
        trial.status = EvalEnums.TrialStatus.FINAL;
        trial.executionResult = budget ? EvalEnums.ExecutionResult.NOT_EXECUTED : EvalEnums.ExecutionResult.CANCELLED;
        trial.taskResult = EvalEnums.TaskResult.UNMEASURED;
        trial.conversationStopReason = budget ? "BUDGET_EXHAUSTED" : "CANCELLED";
        trial.completedAt = ZonedDateTime.now();
        runStore.completeTrial(trial);
        runStore.refreshRunCounts(trial.runId);
        runService.finalizeIfDone(trial.runId);
    }

    private void failDispatch(EvalTrialEntity trial, EvalAttemptEntity attempt, RuntimeException e) {
        LOGGER.error("evaluation trial dispatch failed, trialId={}", trial.id, e);
        trial.status = EvalEnums.TrialStatus.FINAL;
        trial.executionResult = EvalEnums.ExecutionResult.PLATFORM_ERROR;
        trial.taskResult = EvalEnums.TaskResult.UNMEASURED;
        trial.error = truncate(e.getMessage(), 8000);
        trial.completedAt = ZonedDateTime.now();
        runStore.completeTrial(trial);
        attempt.status = "ERROR";
        attempt.detail = truncate(e.getMessage(), 2000);
        attempt.updatedAt = ZonedDateTime.now();
        runStore.updateAttempt(attempt);
        runStore.refreshRunCounts(trial.runId);
        runService.finalizeIfDone(trial.runId);
    }

    private void finishWithoutExecution(EvalTrialEntity trial, EvalAttemptEntity attempt, EvalRunEntity run) {
        trial.status = EvalEnums.TrialStatus.FINAL;
        trial.executionResult = run.status == EvalEnums.RunStatus.BUDGET_EXHAUSTED
            ? EvalEnums.ExecutionResult.NOT_EXECUTED : EvalEnums.ExecutionResult.CANCELLED;
        trial.taskResult = EvalEnums.TaskResult.UNMEASURED;
        trial.completedAt = ZonedDateTime.now();
        runStore.completeTrial(trial);
        attempt.status = "NOT_EXECUTED";
        attempt.updatedAt = ZonedDateTime.now();
        runStore.updateAttempt(attempt);
        runStore.refreshRunCounts(trial.runId);
        runService.finalizeIfDone(trial.runId);
    }

    private EvalCaseEntity findCase(EvalBodies.EvalSpecBody spec, String caseId) {
        var cases = evaluationStore.listCasesByIds(spec.datasetRevisionId, List.of(caseId));
        if (cases.isEmpty()) throw new EvalValidationException("caseId", "case disappeared from the dataset revision");
        return cases.getFirst();
    }

    private EvalAttemptEntity startAttempt(EvalTrialEntity trial) {
        var existing = runStore.listAttempts(trial.id);
        var attempt = new EvalAttemptEntity();
        attempt.id = UUID.randomUUID().toString();
        attempt.trialId = trial.id;
        attempt.attemptNo = existing.size() + 1;
        attempt.dispatchToken = trial.dispatchToken;
        attempt.status = "LEASED";
        attempt.createdAt = ZonedDateTime.now();
        attempt.updatedAt = attempt.createdAt;
        runStore.insertAttempt(attempt);
        return attempt;
    }

    private ZonedDateTime min(ZonedDateTime first, ZonedDateTime second) {
        if (first == null) return second;
        if (second == null) return first;
        return first.isBefore(second) ? first : second;
    }

    record DispatchContext(EvalBodies.EvalSpecBody spec, EvalBodies.CandidateSnapshotBody snapshot,
                           EvalBodies.CaseBody caseBody) {
    }

    record TurnTransitionInput(EvalEnums.InputMode mode, EvalEnums.ExecutionResult outcomeResult,
                               EvalEnums.RunStatus runStatus, int currentTurn, int maxAllowedTurns,
                               ZonedDateTime now, ZonedDateTime deadlineAt) {
    }

    record TurnTransition(boolean terminal, EvalEnums.ExecutionResult executionResult, String stopReason) {
        static TurnTransition awaitNextTurn() {
            return new TurnTransition(false, null, null);
        }

        static TurnTransition terminate(EvalEnums.ExecutionResult executionResult, String stopReason) {
            return new TurnTransition(true, executionResult, stopReason);
        }
    }
}
