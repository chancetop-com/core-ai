package ai.core.server.evaluation.service;

import ai.core.server.evaluation.domain.EvalBodies;
import ai.core.server.evaluation.domain.EvalEnums;
import ai.core.server.evaluation.domain.EvalRunEntity;
import ai.core.server.evaluation.domain.EvalTrialEntity;
import ai.core.server.evaluation.store.EvalRunStore;
import ai.core.server.evaluation.store.EvaluationStore;
import ai.core.utils.JsonUtil;
import core.framework.inject.Inject;
import core.framework.scheduler.Job;
import core.framework.scheduler.JobContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.ZonedDateTime;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * Non-blocking trial scheduler. Drives dispatch, batch reconciliation of running AgentRuns,
 * independent grading submission, and lease expiration recovery.
 *
 * @author stephen
 */
public class EvalSchedulerJob implements Job {
    private static final Logger LOGGER = LoggerFactory.getLogger(EvalSchedulerJob.class);
    private static final int WORKERS = 8;
    private static final int QUEUE_BACKSTOP = 64;
    private static final long LEASE_SECONDS = 120;

    private final String workerId = "eval-worker-" + UUID.randomUUID();
    private final ThreadPoolExecutor executor = new ThreadPoolExecutor(WORKERS, WORKERS, 0, TimeUnit.MILLISECONDS,
        new ArrayBlockingQueue<>(QUEUE_BACKSTOP), Executors.defaultThreadFactory(), new ThreadPoolExecutor.AbortPolicy());

    @Inject
    EvalRunStore runStore;
    @Inject
    EvaluationStore evaluationStore;
    @Inject
    EvalTrialExecutor trialExecutor;
    @Inject
    EvalGradingExecutor gradingExecutor;
    @Inject
    EvalRunService runService;
    @Inject
    EvalAgentRunGateway gateway;

    @Override
    public void execute(JobContext context) {
        var now = ZonedDateTime.now();
        recoverExpiredLeases(now);
        for (var run : runStore.listActiveRuns(now)) {
            processRun(run, now);
        }
    }

    private void processRun(EvalRunEntity run, ZonedDateTime now) {
        try {
            trialExecutor.reconcileExecuting(run, now);
            dispatchGrading(run, now);
            if (handleTerminalRunState(run, now)) return;
            if (run.status != EvalEnums.RunStatus.RUNNING) return;
            dispatchPending(run, now);
            runService.finalizeIfDone(run.id);
        } catch (RuntimeException e) {
            LOGGER.error("evaluation scheduler failed for run, runId={}", run.id, e);
        }
    }

    private boolean handleTerminalRunState(EvalRunEntity run, ZonedDateTime now) {
        if (run.status == EvalEnums.RunStatus.CANCELLING || run.status == EvalEnums.RunStatus.BUDGET_EXHAUSTED) {
            stopRemainingExecution(run.id, now);
            return true;
        }
        if (run.deadlineAt != null && !now.isBefore(run.deadlineAt)) {
            if (runStore.markRunBudgetExhausted(run.id)) {
                stopRemainingExecution(run.id, now);
            } else {
                runService.finalizeIfDone(run.id);
            }
            return true;
        }
        return false;
    }

    private void stopRemainingExecution(String runId, ZonedDateTime now) {
        runStore.markPendingNotExecuted(runId, now);
        for (var trial : runStore.listTrialsByStatus(runId, EvalEnums.TrialStatus.EXECUTING, 200)) {
            gateway.cancel(trial.agentRunId);
        }
        runService.finalizeIfDone(runId);
    }

    private void dispatchPending(EvalRunEntity run, ZonedDateTime now) {
        var specEntity = evaluationStore.getSpecById(run.specId).orElse(null);
        if (specEntity == null) return;
        var spec = JsonUtil.fromJson(EvalBodies.EvalSpecBody.class, specEntity.bodyJson);
        int capacity = spec.agentConcurrency - runStore.countExecutingTrials(run.id);
        if (capacity <= 0) return;
        for (var trial : runStore.findClaimable(run.id, Math.min(capacity, 20), now)) {
            if (!runStore.claimTrial(trial.id, trial.generation, workerId, now.plusSeconds(LEASE_SECONDS))) continue;
            if (!submitDispatch(trial, now)) break;
        }
    }

    private void dispatchGrading(EvalRunEntity run, ZonedDateTime now) {
        for (var trial : runStore.listTrialsByStatus(run.id, EvalEnums.TrialStatus.EXECUTION_TERMINAL, 20)) {
            if (!runStore.claimTrialForGrading(trial.id, trial.generation, workerId, now.plusSeconds(LEASE_SECONDS))) {
                continue;
            }
            if (!gradingExecutor.submit(trial.id, workerId)) {
                runStore.resetExpiredGradingLease(trial.id, trial.generation + 1, now);
                break;
            }
        }
    }

    private boolean submitDispatch(EvalTrialEntity trial, ZonedDateTime now) {
        try {
            executor.submit(() -> trialExecutor.dispatch(trial.id, workerId));
            return true;
        } catch (RejectedExecutionException e) {
            runStore.resetExpiredLease(trial.id, trial.generation + 1, now);
            return false;
        }
    }

    private void recoverExpiredLeases(ZonedDateTime now) {
        for (var trial : runStore.findExpiredLeases(now, 100)) {
            recoverOneExpiredLease(trial, now);
        }
    }

    private void recoverOneExpiredLease(EvalTrialEntity trial, ZonedDateTime now) {
        try {
            if (trial.status == EvalEnums.TrialStatus.LEASED || trial.status == EvalEnums.TrialStatus.PREPARING) {
                runStore.resetExpiredLease(trial.id, trial.generation, now);
                return;
            }
            if (trial.status == EvalEnums.TrialStatus.GRADING) {
                runStore.resetExpiredGradingLease(trial.id, trial.generation, now);
                return;
            }
            gateway.cancel(trial.agentRunId);
            trial.status = EvalEnums.TrialStatus.FINAL;
            trial.executionResult = EvalEnums.ExecutionResult.OUTCOME_UNKNOWN;
            trial.taskResult = EvalEnums.TaskResult.UNMEASURED;
            trial.error = "worker lease expired; runtime termination was not confirmed";
            trial.stopRequestedAt = now;
            trial.completedAt = now;
            if (runStore.completeTrial(trial)) {
                runStore.refreshRunCounts(trial.runId);
                runService.finalizeIfDone(trial.runId);
            }
        } catch (RuntimeException e) {
            LOGGER.error("evaluation lease recovery failed, trialId={}", trial.id, e);
        }
    }
}
