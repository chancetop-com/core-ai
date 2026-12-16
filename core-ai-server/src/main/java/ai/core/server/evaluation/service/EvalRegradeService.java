package ai.core.server.evaluation.service;

import ai.core.server.evaluation.EvalHashing;
import ai.core.server.evaluation.domain.EvalBodies;
import ai.core.server.evaluation.domain.EvalEnums;
import ai.core.server.evaluation.domain.EvalRunEntity;
import ai.core.server.evaluation.domain.EvalSpecEntity;
import ai.core.server.evaluation.domain.EvalTrialEntity;
import ai.core.server.evaluation.domain.EvaluationEntity;
import ai.core.server.evaluation.store.EvalAuditStore;
import ai.core.server.evaluation.store.EvalRunStore;
import ai.core.server.evaluation.store.EvaluationStore;
import ai.core.utils.JsonUtil;
import core.framework.db.Database;
import core.framework.inject.Inject;
import core.framework.web.exception.ConflictException;

import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Creates derived {@code REGRADE} runs that re-evaluate immutable execution outputs and traces
 * from a terminal source run using a different grader suite without re-running the agent.
 *
 * @author stephen
 */
public class EvalRegradeService {
    private static final long GRADING_LEASE_SECONDS = 120;

    @Inject
    EvaluationService evaluationService;
    @Inject
    EvaluationStore evaluationStore;
    @Inject
    EvalRunStore runStore;
    @Inject
    EvalSpecService specService;
    @Inject
    EvalRunService runService;
    @Inject
    EvalAuditStore auditStore;
    @Inject
    Database database;

    public EvalRunEntity regrade(String evaluationId, String sourceRunId, RegradeDraft draft, String actorId) {
        var evaluation = evaluationService.requireRun(evaluationId, actorId);
        validateDraft(draft);
        var sourceRun = runService.getRun(evaluationId, sourceRunId, actorId);
        requireTerminalSource(sourceRun);
        var sourceTrials = runStore.listAllTrials(sourceRunId);
        requireRegradeableTrials(sourceTrials);
        var sourceSpec = evaluationStore.getSpecById(sourceRun.specId)
            .orElseThrow(() -> new EvalValidationException("specId", "source spec is missing"));
        var sourceBody = JsonUtil.fromJson(EvalBodies.EvalSpecBody.class, sourceSpec.bodyJson);
        var requestHash = requestHash(sourceRunId, draft);
        var existing = runStore.findByRequestKey(evaluationId, actorId, draft.requestKey()).orElse(null);
        if (existing != null) return requireSameRequest(existing, requestHash);
        var derivedSpec = createDerivedSpec(evaluation, sourceBody, draft.graderSuiteId(), actorId);
        var derivedRun = buildDerivedRun(new DerivedRunSeed(evaluationId, sourceRun, derivedSpec, sourceBody,
            sourceTrials, draft, requestHash, actorId));
        var derivedTrials = buildDerivedTrials(derivedRun.id, sourceTrials, derivedRun.createdAt);
        persistDerivedRun(derivedRun, derivedTrials, evaluationId, actorId, draft.requestKey(), requestHash);
        recordAudit(evaluationId, derivedRun.id, actorId, sourceRunId, draft.graderSuiteId());
        return derivedRun;
    }

    private void validateDraft(RegradeDraft draft) {
        if (draft == null) throw new EvalValidationException("request", "regrade request is required");
        if (draft.requestKey() == null || draft.requestKey().isBlank()) {
            throw new EvalValidationException("requestKey", "requestKey is required");
        }
        if (draft.requestKey().length() > 200) {
            throw new EvalValidationException("requestKey", "requestKey is too long");
        }
        if (draft.graderSuiteId() == null || draft.graderSuiteId().isBlank()) {
            throw new EvalValidationException("graderSuiteId", "graderSuiteId is required");
        }
    }

    private void requireTerminalSource(EvalRunEntity sourceRun) {
        var status = sourceRun.status;
        boolean terminal = status == EvalEnums.RunStatus.COMPLETED
            || status == EvalEnums.RunStatus.COMPLETED_WITH_ERRORS
            || status == EvalEnums.RunStatus.CANCELLED
            || status == EvalEnums.RunStatus.BUDGET_EXHAUSTED;
        if (!terminal) {
            throw new EvalValidationException("sourceRunId", "only terminal runs can be regraded: " + status);
        }
    }

    private void requireRegradeableTrials(List<EvalTrialEntity> trials) {
        for (var trial : trials) {
            if (trial.status == EvalEnums.TrialStatus.FINAL || trial.status == EvalEnums.TrialStatus.EXECUTION_TERMINAL) {
                return;
            }
        }
        throw new EvalValidationException("sourceRunId", "source run has no execution-terminal or final trials to regrade");
    }

    private EvalSpecEntity createDerivedSpec(EvaluationEntity evaluation,
                                             EvalBodies.EvalSpecBody sourceBody, String graderSuiteId, String actorId) {
        var specDraft = new EvalSpecDraft(sourceBody.datasetRevisionId, graderSuiteId, sourceBody.profile,
            sourceBody.repetitions, sourceBody.agentConcurrency, sourceBody.trialDeadlineSeconds,
            sourceBody.trialMaxTurns, sourceBody.runDeadlineSeconds, sourceBody.split,
            sourceBody.caseIds, sourceBody.defaultEvaluationClock,
            sourceBody.simulatorModel, sourceBody.simulatorTemperature);
        return specService.create(evaluation, specDraft, actorId);
    }

    private EvalRunEntity buildDerivedRun(DerivedRunSeed seed) {
        var now = ZonedDateTime.now();
        var run = new EvalRunEntity();
        run.id = UUID.randomUUID().toString();
        run.evaluationId = seed.evaluationId();
        run.actorId = seed.actorId();
        run.requestKey = seed.draft().requestKey();
        run.requestHash = seed.requestHash();
        run.specId = seed.derivedSpec().id;
        run.snapshotId = seed.sourceRun().snapshotId;
        run.purpose = seed.sourceRun().purpose == null ? EvalEnums.Purpose.FORMAL : seed.sourceRun().purpose;
        run.runMode = EvalEnums.RunMode.REGRADE;
        run.regradeOfRunId = seed.sourceRun().id;
        run.experimentLabel = seed.draft().experimentLabel();
        run.status = EvalEnums.RunStatus.RUNNING;
        run.plannedTrials = seed.sourceTrials().size();
        run.startedTrials = countStarted(seed.sourceTrials());
        run.succeededTrials = 0;
        run.failedTrials = 0;
        run.unmeasuredTrials = 0;
        var deadlineSeconds = seed.sourceBody().runDeadlineSeconds == null ? 3600 : seed.sourceBody().runDeadlineSeconds;
        run.deadlineAt = now.plusSeconds(deadlineSeconds);
        run.createdAt = now;
        run.startedAt = now;
        return run;
    }

    private List<EvalTrialEntity> buildDerivedTrials(String derivedRunId, List<EvalTrialEntity> sourceTrials, ZonedDateTime now) {
        var derived = new ArrayList<EvalTrialEntity>(sourceTrials.size());
        for (var source : sourceTrials) {
            var trial = new EvalTrialEntity();
            trial.id = UUID.randomUUID().toString();
            trial.runId = derivedRunId;
            trial.caseId = source.caseId;
            trial.caseHash = source.caseHash;
            trial.repetitionIndex = source.repetitionIndex;
            trial.split = source.split;
            trial.weight = source.weight;
            trial.agentRunId = source.agentRunId;
            trial.executionResult = source.executionResult;
            trial.actualOutput = source.actualOutput;
            trial.turnCount = source.turnCount;
            trial.completedUserTurns = source.completedUserTurns;
            trial.conversationStopReason = source.conversationStopReason;
            trial.traceJson = source.traceJson;
            trial.artifactsJson = source.artifactsJson;
            trial.usageJson = stripPriorJudgeUsage(source.usageJson);
            trial.simulatorUsageJson = source.simulatorUsageJson;
            trial.error = source.error;
            trial.stopRequestedAt = source.stopRequestedAt;
            trial.stopConfirmedAt = source.stopConfirmedAt;
            trial.startedAt = source.startedAt;
            trial.createdAt = now;
            trial.generation = 0;
            if (source.status == EvalEnums.TrialStatus.FINAL || source.status == EvalEnums.TrialStatus.EXECUTION_TERMINAL) {
                trial.status = EvalEnums.TrialStatus.EXECUTION_TERMINAL;
                trial.leaseUntil = now.plusSeconds(GRADING_LEASE_SECONDS);
            } else {
                trial.status = EvalEnums.TrialStatus.FINAL;
                trial.executionResult = EvalEnums.ExecutionResult.NOT_EXECUTED;
                trial.taskResult = EvalEnums.TaskResult.UNMEASURED;
                trial.completedAt = now;
            }
            derived.add(trial);
        }
        return derived;
    }

    private void persistDerivedRun(EvalRunEntity run, List<EvalTrialEntity> trials, String evaluationId,
                                   String actorId, String requestKey, String requestHash) {
        if (database == null) {
            runStore.insertRun(run);
            runStore.insertTrials(trials);
            return;
        }
        try (var transaction = database.beginTransaction()) {
            runStore.insertRun(run);
            runStore.insertTrials(trials);
            transaction.commit();
        } catch (RuntimeException e) {
            var raced = runStore.findByRequestKey(evaluationId, actorId, requestKey).orElse(null);
            if (raced != null) {
                requireSameRequest(raced, requestHash);
                return;
            }
            throw e;
        }
    }

    private String stripPriorJudgeUsage(String usageJson) {
        if (usageJson == null || usageJson.isBlank()) return null;
        try {
            var usage = JsonUtil.fromJson(EvalBodies.TrialUsage.class, usageJson);
            usage.judgeInputTokens = null;
            usage.judgeOutputTokens = null;
            usage.judgeCostUsd = null;
            return JsonUtil.toJson(usage);
        } catch (RuntimeException e) {
            return usageJson;
        }
    }

    private int countStarted(List<EvalTrialEntity> trials) {
        int count = 0;
        for (var trial : trials) {
            if (trial.startedAt != null) count++;
        }
        return count;
    }

    private String requestHash(String sourceRunId, RegradeDraft draft) {
        return EvalHashing.hashObject(Map.of(
            "sourceRunId", sourceRunId,
            "graderSuiteId", draft.graderSuiteId(),
            "experimentLabel", draft.experimentLabel() == null ? "" : draft.experimentLabel()));
    }

    private EvalRunEntity requireSameRequest(EvalRunEntity existing, String requestHash) {
        if (!requestHash.equals(existing.requestHash)) {
            throw new ConflictException("idempotency key was already used with a different request");
        }
        return existing;
    }

    private void recordAudit(String evaluationId, String runId, String actorId, String sourceRunId, String graderSuiteId) {
        if (auditStore != null) {
            auditStore.record(evaluationId, runId, actorId, "REGRADE_STARTED",
                "sourceRunId=" + sourceRunId + ",graderSuiteId=" + graderSuiteId);
        }
    }

    public record RegradeDraft(String graderSuiteId, String requestKey, String experimentLabel) {
    }

    private record DerivedRunSeed(String evaluationId, EvalRunEntity sourceRun, EvalSpecEntity derivedSpec,
                                  EvalBodies.EvalSpecBody sourceBody, List<EvalTrialEntity> sourceTrials,
                                  RegradeDraft draft, String requestHash, String actorId) {
    }
}
