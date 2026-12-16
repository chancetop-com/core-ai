package ai.core.server.evaluation.service;

import ai.core.server.evaluation.domain.EvalBodies;
import ai.core.server.evaluation.domain.EvalEnums;
import ai.core.server.evaluation.domain.EvalRunEntity;
import ai.core.server.evaluation.domain.EvalTrialEntity;
import ai.core.server.evaluation.domain.EvalTrialTurnEntity;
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
 * Non-blocking trial scheduler. Drives dispatch, multi-turn next-turn advancement, batch
 * reconciliation of running AgentRuns, independent grading submission, and lease expiration recovery.
 *
 * @author stephen
 */
public class EvalSchedulerJob implements Job {
    private static final Logger LOGGER = LoggerFactory.getLogger(EvalSchedulerJob.class);
    private static final int WORKERS = 8;
    private static final int QUEUE_BACKSTOP = 64;
    private static final long LEASE_SECONDS = 120;

    static LeaseRecoveryAction decideLeaseRecovery(EvalTrialEntity trial, EvalTrialTurnEntity nextTurn, ZonedDateTime now) {
        if (trial.status == EvalEnums.TrialStatus.LEASED) {
            return LeaseRecoveryAction.RESET_TO_PENDING;
        }
        if (trial.status == EvalEnums.TrialStatus.PREPARING) {
            if (nextTurn != null && nextTurn.agentRunId != null && !nextTurn.agentRunId.isBlank()) {
                return LeaseRecoveryAction.RECOVER_TO_EXECUTING;
            }
            int completedTurns = trial.completedUserTurns == null ? 0 : trial.completedUserTurns;
            if (completedTurns == 0) {
                return LeaseRecoveryAction.RESET_TO_PENDING;
            }
            if (trial.trialDeadlineAt != null && !now.isBefore(trial.trialDeadlineAt)) {
                return LeaseRecoveryAction.FAIL_DEADLINE_EXCEEDED;
            }
            return LeaseRecoveryAction.RESET_TO_AWAITING_NEXT_TURN;
        }
        if (trial.status == EvalEnums.TrialStatus.AWAITING_NEXT_TURN) {
            return LeaseRecoveryAction.FAIL_DEADLINE_EXCEEDED;
        }
        if (trial.status == EvalEnums.TrialStatus.GRADING) {
            return LeaseRecoveryAction.RESET_TO_EXECUTION_TERMINAL;
        }
        return LeaseRecoveryAction.CANCEL_AND_OUTCOME_UNKNOWN;
    }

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
            dispatchNextTurns(run, now);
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
        runStore.markAwaitingNextTurnCancelled(runId, now);
        for (var trial : runStore.listTrialsByStatus(runId, EvalEnums.TrialStatus.EXECUTING, 200)) {
            gateway.cancel(trial.agentRunId);
        }
        runService.finalizeIfDone(runId);
    }

    private void dispatchNextTurns(EvalRunEntity run, ZonedDateTime now) {
        for (var trial : runStore.listTrialsByStatus(run.id, EvalEnums.TrialStatus.AWAITING_NEXT_TURN, 20)) {
            if (!runStore.claimNextTurn(trial.id, trial.generation, workerId, now.plusSeconds(LEASE_SECONDS))) {
                continue;
            }
            if (!submitNextTurn(trial, run, now)) break;
        }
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

    private boolean submitNextTurn(EvalTrialEntity trial, EvalRunEntity run, ZonedDateTime now) {
        try {
            executor.submit(() -> trialExecutor.advanceNextTurn(trial.id, workerId));
            return true;
        } catch (RejectedExecutionException e) {
            var lease = trial.trialDeadlineAt != null ? trial.trialDeadlineAt : run.deadlineAt;
            runStore.resetExpiredNextTurnLease(trial.id, trial.generation + 1, lease != null ? lease : now);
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
            EvalTrialTurnEntity nextTurn = null;
            if (trial.status == EvalEnums.TrialStatus.PREPARING) {
                int nextTurnIndex = (trial.completedUserTurns == null ? 0 : trial.completedUserTurns) + 1;
                nextTurn = runStore.getTrialTurn(trial.id, nextTurnIndex).orElse(null);
            }
            var action = decideLeaseRecovery(trial, nextTurn, now);
            applyLeaseRecovery(action, trial, nextTurn, now);
        } catch (RuntimeException e) {
            LOGGER.error("evaluation lease recovery failed, trialId={}", trial.id, e);
        }
    }

    private void applyLeaseRecovery(LeaseRecoveryAction action, EvalTrialEntity trial,
                                    EvalTrialTurnEntity nextTurn, ZonedDateTime now) {
        switch (action) {
            case RESET_TO_PENDING -> runStore.resetExpiredLease(trial.id, trial.generation, now);
            case RESET_TO_AWAITING_NEXT_TURN -> runStore.resetExpiredNextTurnLease(
                trial.id, trial.generation, trial.trialDeadlineAt != null ? trial.trialDeadlineAt : now.plusSeconds(LEASE_SECONDS));
            case RECOVER_TO_EXECUTING -> runStore.recoverPreparingToExecuting(
                trial.id, trial.generation, nextTurn.agentRunId, now.plusSeconds(LEASE_SECONDS));
            case RESET_TO_EXECUTION_TERMINAL -> runStore.resetExpiredGradingLease(trial.id, trial.generation, now);
            case FAIL_DEADLINE_EXCEEDED -> completeRecoveredTrial(trial, now, new RecoveryOutcome(
                EvalEnums.ExecutionResult.TIMEOUT, EvalEnums.TaskResult.FAILURE, "DEADLINE_EXCEEDED",
                "trial deadline exceeded while awaiting next turn", false));
            case CANCEL_AND_OUTCOME_UNKNOWN -> {
                gateway.cancel(trial.agentRunId);
                completeRecoveredTrial(trial, now, new RecoveryOutcome(
                    EvalEnums.ExecutionResult.OUTCOME_UNKNOWN, EvalEnums.TaskResult.UNMEASURED, "LEASE_EXPIRED",
                    "worker lease expired; runtime termination was not confirmed", true));
            }
            default -> throw new IllegalStateException("unexpected lease recovery action: " + action);
        }
    }

    private void completeRecoveredTrial(EvalTrialEntity trial, ZonedDateTime now, RecoveryOutcome outcome) {
        trial.status = EvalEnums.TrialStatus.FINAL;
        trial.executionResult = outcome.executionResult();
        trial.taskResult = outcome.taskResult();
        trial.conversationStopReason = outcome.stopReason();
        trial.error = outcome.error();
        if (outcome.stopRequested()) trial.stopRequestedAt = now;
        trial.completedAt = now;
        if (runStore.completeTrial(trial)) {
            runStore.refreshRunCounts(trial.runId);
            runService.finalizeIfDone(trial.runId);
        }
    }

    private record RecoveryOutcome(EvalEnums.ExecutionResult executionResult, EvalEnums.TaskResult taskResult,
                                   String stopReason, String error, boolean stopRequested) {
    }

    enum LeaseRecoveryAction {
        RESET_TO_PENDING,
        RESET_TO_AWAITING_NEXT_TURN,
        RECOVER_TO_EXECUTING,
        RESET_TO_EXECUTION_TERMINAL,
        FAIL_DEADLINE_EXCEEDED,
        CANCEL_AND_OUTCOME_UNKNOWN
    }
}
