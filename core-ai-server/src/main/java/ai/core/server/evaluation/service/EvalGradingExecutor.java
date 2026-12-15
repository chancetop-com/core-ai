package ai.core.server.evaluation.service;

import ai.core.server.evaluation.EvalHashing;
import ai.core.server.evaluation.domain.EvalBodies;
import ai.core.server.evaluation.domain.EvalCaseEntity;
import ai.core.server.evaluation.domain.EvalEnums;
import ai.core.server.evaluation.domain.EvalGradingEntity;
import ai.core.server.evaluation.domain.EvalRunEntity;
import ai.core.server.evaluation.domain.EvalTrialEntity;
import ai.core.server.evaluation.grading.EvalGraderEngine;
import ai.core.server.evaluation.grading.GradingContext;
import ai.core.server.evaluation.store.EvalRunStore;
import ai.core.server.evaluation.store.EvaluationStore;
import ai.core.utils.JsonUtil;
import core.framework.inject.Inject;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Duration;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * Executes grading for execution-terminal trials in a dedicated worker pool decoupled from
 * agent execution concurrency.
 *
 * @author stephen
 */
public class EvalGradingExecutor {
    private static final Logger LOGGER = LoggerFactory.getLogger(EvalGradingExecutor.class);
    private static final int WORKERS = 8;
    private static final int QUEUE_BACKSTOP = 64;

    public static EvalEnums.TaskResult taskResult(EvalEnums.ExecutionResult executionResult, EvalBodies.GradingBundle bundle) {
        if (executionResult == EvalEnums.ExecutionResult.AGENT_FAILED || executionResult == EvalEnums.ExecutionResult.TIMEOUT) {
            return EvalEnums.TaskResult.FAILURE;
        }
        if (executionResult != EvalEnums.ExecutionResult.SUCCEEDED) return EvalEnums.TaskResult.UNMEASURED;
        if (bundle == null || bundle.results == null) return EvalEnums.TaskResult.UNMEASURED;
        boolean anyRequired = false;
        boolean anyFail = false;
        boolean allPass = true;
        for (var result : bundle.results) {
            if (!Boolean.TRUE.equals(result.required)) continue;
            anyRequired = true;
            if (!EvalEnums.GradingStatus.COMPLETED.name().equals(result.status)) {
                allPass = false;
                continue;
            }
            if (EvalEnums.Verdict.FAIL.name().equals(result.verdict)) {
                anyFail = true;
            } else if (!EvalEnums.Verdict.PASS.name().equals(result.verdict)) {
                allPass = false;
            }
        }
        if (!anyRequired) return EvalEnums.TaskResult.UNMEASURED;
        if (anyFail) return EvalEnums.TaskResult.FAILURE;
        return allPass ? EvalEnums.TaskResult.SUCCESS : EvalEnums.TaskResult.UNMEASURED;
    }

    private final ThreadPoolExecutor executor = new ThreadPoolExecutor(WORKERS, WORKERS, 0, TimeUnit.MILLISECONDS,
        new ArrayBlockingQueue<>(QUEUE_BACKSTOP), Executors.defaultThreadFactory(), new ThreadPoolExecutor.AbortPolicy());

    @Inject
    EvalRunStore runStore;
    @Inject
    EvaluationStore evaluationStore;
    @Inject
    EvalGraderEngine graderEngine;
    @Inject
    EvalRunService runService;

    public boolean submit(String trialId, String owner) {
        try {
            executor.submit(() -> gradeTrial(trialId, owner));
            return true;
        } catch (RejectedExecutionException e) {
            return false;
        }
    }

    public void gradeTrial(String trialId, String owner) {
        var trial = runStore.getTrial(trialId).orElse(null);
        if (trial == null || trial.status != EvalEnums.TrialStatus.GRADING || !owner.equals(trial.owner)) return;
        var run = runStore.getRun(trial.runId).orElse(null);
        if (run == null) return;
        try {
            var context = loadContext(run, trial);
            var bundle = gradeAndRecord(context, trial);
            trial.gradingJson = JsonUtil.toJson(bundle);
            trial.taskResult = taskResult(trial.executionResult, bundle);
            trial.status = EvalEnums.TrialStatus.FINAL;
            trial.completedAt = ZonedDateTime.now();
            if (!runStore.completeTrial(trial)) {
                updateLatestAttempt(trial.id, "STALE", null);
                return;
            }
            updateLatestAttempt(trial.id, "COMPLETED", trial.taskResult == null ? null : trial.taskResult.name());
            runStore.refreshRunCounts(trial.runId);
            runService.finalizeIfDone(trial.runId);
        } catch (RuntimeException e) {
            failGrading(trial, e);
        }
    }

    private GradingContext loadContext(EvalRunEntity run, EvalTrialEntity trial) {
        var specEntity = evaluationStore.getSpecById(run.specId).orElseThrow();
        var spec = JsonUtil.fromJson(EvalBodies.EvalSpecBody.class, specEntity.bodyJson);
        var evalCase = findCase(spec, trial.caseId);
        var caseBody = JsonUtil.fromJson(EvalBodies.CaseBody.class, evalCase.bodyJson);
        var trajectory = parseTrajectory(trial.traceJson);
        var usage = parseUsage(trial.usageJson);
        var durationMs = trial.startedAt != null
            ? Math.max(0, Duration.between(trial.startedAt, ZonedDateTime.now()).toMillis()) : null;
        return new GradingContext(caseBody, trial.executionResult, trial.actualOutput, trajectory,
            trial.artifactsJson, usage, durationMs, spec.graderSuiteId);
    }

    private EvalBodies.GradingBundle gradeAndRecord(GradingContext context, EvalTrialEntity trial) {
        var suite = evaluationStore.getGraderSuiteById(context.graderSuiteId()).orElseThrow();
        var suiteBody = JsonUtil.fromJson(EvalBodies.GraderSuiteBody.class, suite.bodyJson);
        var bundle = graderEngine.grade(suiteBody, context);
        var grading = new EvalGradingEntity();
        grading.id = UUID.randomUUID().toString();
        grading.trialId = trial.id;
        grading.graderSuiteId = context.graderSuiteId();
        grading.outputHash = EvalHashing.sha256Hex(trial.actualOutput == null ? "" : trial.actualOutput);
        grading.generation = trial.generation;
        grading.status = EvalEnums.GradingStatus.COMPLETED;
        grading.resultsJson = JsonUtil.toJson(bundle);
        grading.createdAt = ZonedDateTime.now();
        grading.completedAt = grading.createdAt;
        runStore.insertGrading(grading);
        return bundle;
    }

    private void failGrading(EvalTrialEntity trial, RuntimeException e) {
        LOGGER.error("evaluation grading failed, trialId={}", trial.id, e);
        if (trial.executionResult == null) {
            trial.executionResult = EvalEnums.ExecutionResult.PLATFORM_ERROR;
        }
        trial.taskResult = EvalEnums.TaskResult.UNMEASURED;
        trial.status = EvalEnums.TrialStatus.FINAL;
        trial.completedAt = ZonedDateTime.now();
        trial.error = truncate(e.getMessage(), 8000);
        runStore.completeTrial(trial);
        updateLatestAttempt(trial.id, "ERROR", truncate(e.getMessage(), 2000));
        runStore.refreshRunCounts(trial.runId);
        runService.finalizeIfDone(trial.runId);
    }

    private void updateLatestAttempt(String trialId, String status, String detail) {
        var attempts = runStore.listAttempts(trialId);
        if (attempts.isEmpty()) return;
        var latest = attempts.getLast();
        latest.status = status;
        latest.detail = detail;
        latest.updatedAt = ZonedDateTime.now();
        runStore.updateAttempt(latest);
    }

    private EvalCaseEntity findCase(EvalBodies.EvalSpecBody spec, String caseId) {
        var cases = evaluationStore.listCasesByIds(spec.datasetRevisionId, List.of(caseId));
        if (cases.isEmpty()) throw new EvalValidationException("caseId", "case disappeared from the dataset revision");
        return cases.getFirst();
    }

    private EvalBodies.EvalTrajectory parseTrajectory(String traceJson) {
        if (traceJson == null || traceJson.isBlank()) return null;
        return JsonUtil.fromJson(EvalBodies.EvalTrajectory.class, traceJson);
    }

    private EvalBodies.TrialUsage parseUsage(String usageJson) {
        if (usageJson == null || usageJson.isBlank()) return null;
        return JsonUtil.fromJson(EvalBodies.TrialUsage.class, usageJson);
    }

    private String truncate(String value, int max) {
        if (value == null) return null;
        return value.length() <= max ? value : value.substring(0, max);
    }
}
