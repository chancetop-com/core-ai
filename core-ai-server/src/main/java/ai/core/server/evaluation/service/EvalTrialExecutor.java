package ai.core.server.evaluation.service;

import ai.core.server.evaluation.domain.EvalAttemptEntity;
import ai.core.server.evaluation.domain.EvalBodies;
import ai.core.server.evaluation.domain.EvalCaseEntity;
import ai.core.server.evaluation.domain.EvalEnums;
import ai.core.server.evaluation.domain.EvalRunEntity;
import ai.core.server.evaluation.domain.EvalTrialEntity;
import ai.core.server.evaluation.store.EvalRunStore;
import ai.core.server.evaluation.store.EvaluationStore;
import ai.core.utils.JsonUtil;
import core.framework.inject.Inject;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.ZonedDateTime;
import java.util.List;
import java.util.UUID;

/**
 * Dispatches leased trials to the native Agent runtime without blocking worker threads and
 * reconciles completed AgentRuns into execution-terminal trials.
 *
 * @author stephen
 */
public class EvalTrialExecutor {
    private static final Logger LOGGER = LoggerFactory.getLogger(EvalTrialExecutor.class);
    private static final long LEASE_GRACE_SECONDS = 15;
    private static final long GRADING_WAIT_LEASE_SECONDS = 120;

    @Inject
    EvalRunStore runStore;
    @Inject
    EvaluationStore evaluationStore;
    @Inject
    EvalAgentRunGateway gateway;
    @Inject
    EvalRunService runService;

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

    public void reconcileExecuting(EvalRunEntity run, ZonedDateTime now) {
        var snapshotModel = loadSnapshotModel(run.snapshotId);
        for (var trial : runStore.listTrialsByStatus(run.id, EvalEnums.TrialStatus.EXECUTING, 100)) {
            if (trial.agentRunId == null || trial.agentRunId.isBlank()) continue;
            var polled = gateway.poll(trial.agentRunId);
            if (polled.isEmpty()) continue;
            applyOutcome(trial, polled.get(), snapshotModel, now);
        }
    }

    private void prepareAndStart(EvalTrialEntity trial, EvalRunEntity run, EvalAttemptEntity attempt) {
        if (!runStore.markTrialStatus(trial.id, trial.generation, EvalEnums.TrialStatus.PREPARING.name())) return;
        var context = loadContext(run, trial.caseId);
        var startedAt = ZonedDateTime.now();
        var deadline = min(run.deadlineAt, startedAt.plusSeconds(context.spec().trialDeadlineSeconds));
        var dispatchToken = UUID.randomUUID().toString();
        if (!runStore.markTrialExecuting(trial.id, trial.generation, null, dispatchToken,
            startedAt, deadline.plusSeconds(LEASE_GRACE_SECONDS))) {
            return;
        }
        var variables = context.caseBody().input == null ? null : context.caseBody().input.variables;
        var input = context.caseBody().input == null ? "" : context.caseBody().input.text;
        var clock = effectiveClock(context.caseBody(), context.spec());
        var mockConfigJson = buildMockConfigJson(context);
        var request = new EvalAgentRunGateway.DispatchRequest(context.snapshot(), run.actorId, input, variables,
            clock, mockConfigJson, context.spec().trialMaxTurns, context.spec().trialDeadlineSeconds);
        var agentRunId = gateway.start(request);
        trial.agentRunId = agentRunId;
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
        trial.leaseUntil = now.plusSeconds(GRADING_WAIT_LEASE_SECONDS);
        if (!runStore.markTrialExecutionTerminal(trial)) return;
        updateLatestAttempt(trial.id, "EXECUTION_TERMINAL", outcome.result().name(), now);
    }

    private String buildMockConfigJson(DispatchContext context) {
        if (!EvalEnums.Profile.MOCK_TOOLS.name().equals(context.spec().profile)) return null;
        var config = new EvalMockToolProvider.RuntimeConfig();
        config.declaredTools = context.snapshot().declaredTools;
        var env = context.caseBody().environment;
        config.mockResponses = env == null ? null : env.mockResponses;
        config.strictMock = env == null || !Boolean.FALSE.equals(env.strictMock);
        return JsonUtil.toJson(config);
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

    private String enrichUsageModel(String usageJson, String snapshotModel) {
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

    private boolean executable(EvalRunEntity run) {
        return run.status == EvalEnums.RunStatus.RUNNING && !ZonedDateTime.now().isAfter(run.deadlineAt);
    }

    private DispatchContext loadContext(EvalRunEntity run, String caseId) {
        var specEntity = evaluationStore.getSpecById(run.specId).orElseThrow();
        var spec = JsonUtil.fromJson(EvalBodies.EvalSpecBody.class, specEntity.bodyJson);
        var snapshotEntity = evaluationStore.getSnapshot(run.snapshotId).orElseThrow();
        var snapshot = JsonUtil.fromJson(EvalBodies.CandidateSnapshotBody.class, snapshotEntity.snapshotJson);
        var evalCase = findCase(spec, caseId);
        var caseBody = JsonUtil.fromJson(EvalBodies.CaseBody.class, evalCase.bodyJson);
        return new DispatchContext(spec, snapshot, caseBody);
    }

    private String effectiveClock(EvalBodies.CaseBody caseBody, EvalBodies.EvalSpecBody spec) {
        if (caseBody.environment != null && caseBody.environment.clock != null && !caseBody.environment.clock.isBlank()) {
            return caseBody.environment.clock;
        }
        return spec.defaultEvaluationClock;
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

    private void updateLatestAttempt(String trialId, String status, String detail, ZonedDateTime now) {
        var attempts = runStore.listAttempts(trialId);
        if (attempts.isEmpty()) return;
        var latest = attempts.getLast();
        latest.status = status;
        latest.detail = detail;
        latest.updatedAt = now;
        runStore.updateAttempt(latest);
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
        return first.isBefore(second) ? first : second;
    }

    private String truncate(String value, int max) {
        if (value == null) return null;
        return value.length() <= max ? value : value.substring(0, max);
    }

    private record DispatchContext(EvalBodies.EvalSpecBody spec, EvalBodies.CandidateSnapshotBody snapshot,
                                   EvalBodies.CaseBody caseBody) {
    }
}
