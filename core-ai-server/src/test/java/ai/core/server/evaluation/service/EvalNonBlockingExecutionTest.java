package ai.core.server.evaluation.service;

import ai.core.server.evaluation.domain.BaselineHistoryEntity;
import ai.core.server.evaluation.domain.CandidateSnapshotEntity;
import ai.core.server.evaluation.domain.DatasetRevisionEntity;
import ai.core.server.evaluation.domain.EvalAttemptEntity;
import ai.core.server.evaluation.domain.EvalBodies;
import ai.core.server.evaluation.domain.EvalCaseEntity;
import ai.core.server.evaluation.domain.EvalEnums;
import ai.core.server.evaluation.domain.EvalGradingEntity;
import ai.core.server.evaluation.domain.EvalRunEntity;
import ai.core.server.evaluation.domain.EvalSpecEntity;
import ai.core.server.evaluation.domain.EvalTrialEntity;
import ai.core.server.evaluation.domain.EvaluationEntity;
import ai.core.server.evaluation.domain.GraderSuiteEntity;
import ai.core.server.evaluation.grading.EvalGraderEngine;
import ai.core.server.evaluation.store.EvalRunStore;
import ai.core.server.evaluation.store.EvaluationStore;
import ai.core.utils.JsonUtil;
import org.junit.jupiter.api.Test;

import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

/**
 * @author stephen
 */
class EvalNonBlockingExecutionTest {
    @Test
    void dispatchReconcileAndGradePersistTrajectoryAndClock() {
        var harness = new Harness();
        var dispatchedClock = new AtomicReference<String>();
        var gateway = new EvalAgentRunGateway() {
            @Override
            public String start(DispatchRequest request) {
                dispatchedClock.set(request.evaluationClock());
                return "agent-run-1";
            }

            @Override
            public Optional<Outcome> poll(String agentRunId) {
                return Optional.of(new Outcome(EvalEnums.ExecutionResult.SUCCEEDED, "42",
                    "{\"traceId\":\"t-1\",\"turnCount\":1,\"steps\":[],\"toolCalls\":[]}",
                    "[{\"fileName\":\"a.txt\"}]",
                    "{\"inputTokens\":10,\"outputTokens\":5}", null));
            }
        };
        harness.wire(gateway);

        assertTrue(harness.runStore.claimTrial("trial-1", 0, "worker-1", ZonedDateTime.now().plusMinutes(2)));
        harness.trialExecutor.dispatch("trial-1", "worker-1");

        var afterDispatch = harness.runStore.getTrial("trial-1").orElseThrow();
        assertEquals(EvalEnums.TrialStatus.EXECUTING, afterDispatch.status);
        assertEquals("agent-run-1", afterDispatch.agentRunId);
        assertEquals("2026-06-01T10:00:00Z", dispatchedClock.get());

        harness.trialExecutor.reconcileExecuting(harness.run, ZonedDateTime.now());
        var afterReconcile = harness.runStore.getTrial("trial-1").orElseThrow();
        assertEquals(EvalEnums.TrialStatus.EXECUTION_TERMINAL, afterReconcile.status);
        assertEquals("42", afterReconcile.actualOutput);
        assertTrue(afterReconcile.traceJson.contains("\"traceId\":\"t-1\""));
        assertTrue(afterReconcile.artifactsJson.contains("a.txt"));

        assertTrue(harness.runStore.claimTrialForGrading("trial-1", 1, "worker-2", ZonedDateTime.now().plusMinutes(2)));
        harness.gradingExecutor.gradeTrial("trial-1", "worker-2");

        var finalized = harness.runStore.getTrial("trial-1").orElseThrow();
        assertEquals(EvalEnums.TrialStatus.FINAL, finalized.status);
        assertEquals(EvalEnums.TaskResult.SUCCESS, finalized.taskResult);
        assertEquals(1, harness.runStore.gradings.size());
        var bundle = JsonUtil.fromJson(EvalBodies.GradingBundle.class, finalized.gradingJson);
        assertEquals("suite-1", bundle.graderSuiteId);
        assertEquals(1, bundle.results.size());
        assertEquals(EvalEnums.Verdict.PASS.name(), bundle.results.get(0).verdict);
    }

    @Test
    void failedExecutionProducesNotRunTargetFailedOnceWithoutRewrite() {
        var harness = new Harness();
        var gateway = new EvalAgentRunGateway() {
            @Override
            public String start(DispatchRequest request) {
                return "agent-run-2";
            }

            @Override
            public Optional<Outcome> poll(String agentRunId) {
                return Optional.of(new Outcome(EvalEnums.ExecutionResult.AGENT_FAILED, null,
                    "{\"traceId\":\"t-2\",\"turnCount\":1,\"steps\":[],\"toolCalls\":[]}",
                    null, null, "max turns reached"));
            }
        };
        harness.wire(gateway);

        harness.runStore.claimTrial("trial-1", 0, "worker-1", ZonedDateTime.now().plusMinutes(2));
        harness.trialExecutor.dispatch("trial-1", "worker-1");
        harness.trialExecutor.reconcileExecuting(harness.run, ZonedDateTime.now());
        harness.runStore.claimTrialForGrading("trial-1", 1, "worker-2", ZonedDateTime.now().plusMinutes(2));
        harness.gradingExecutor.gradeTrial("trial-1", "worker-2");

        var finalized = harness.runStore.getTrial("trial-1").orElseThrow();
        assertEquals(EvalEnums.TrialStatus.FINAL, finalized.status);
        assertEquals(EvalEnums.ExecutionResult.AGENT_FAILED, finalized.executionResult);
        assertEquals(EvalEnums.TaskResult.FAILURE, finalized.taskResult);
        var bundle = JsonUtil.fromJson(EvalBodies.GradingBundle.class, finalized.gradingJson);
        assertEquals("suite-1", bundle.graderSuiteId);
        assertEquals(1, bundle.results.size());
        assertEquals(EvalEnums.GradingStatus.NOT_RUN_TARGET_FAILED.name(), bundle.results.get(0).status);
    }

    @Test
    void schedulerRecoversExpiredGradingAndExecutingLeasesDifferently() {
        var harness = new Harness();
        var cancelled = new ArrayList<String>();
        var gateway = new EvalAgentRunGateway() {
            @Override
            public void cancel(String agentRunId) {
                cancelled.add(agentRunId);
            }
        };
        harness.wire(gateway);
        var regraded = new ArrayList<String>();
        harness.schedulerJob.gradingExecutor = new EvalGradingExecutor() {
            @Override
            public boolean submit(String trialId, String owner) {
                regraded.add(trialId);
                return false;
            }
        };

        var gradingTrial = harness.newTrial("trial-g", 0);
        gradingTrial.status = EvalEnums.TrialStatus.GRADING;
        gradingTrial.owner = "dead-worker";
        gradingTrial.leaseUntil = ZonedDateTime.now().minusSeconds(10);
        harness.runStore.trials.put(gradingTrial.id, gradingTrial);

        var executingTrial = harness.newTrial("trial-e", 1);
        executingTrial.status = EvalEnums.TrialStatus.EXECUTING;
        executingTrial.agentRunId = "agent-run-stale";
        executingTrial.owner = "dead-worker";
        executingTrial.leaseUntil = ZonedDateTime.now().minusSeconds(10);
        harness.runStore.trials.put(executingTrial.id, executingTrial);

        harness.runStore.trials.remove("trial-1");
        harness.schedulerJob.execute(null);

        assertEquals(EvalEnums.TrialStatus.EXECUTION_TERMINAL,
            harness.runStore.getTrial("trial-g").orElseThrow().status);
        assertEquals(List.of("trial-g"), regraded);
        var recoveredExecuting = harness.runStore.getTrial("trial-e").orElseThrow();
        assertEquals(EvalEnums.TrialStatus.FINAL, recoveredExecuting.status);
        assertEquals(EvalEnums.ExecutionResult.OUTCOME_UNKNOWN, recoveredExecuting.executionResult);
        assertEquals(EvalEnums.TaskResult.UNMEASURED, recoveredExecuting.taskResult);
        assertEquals(List.of("agent-run-stale"), cancelled);
        assertNotNull(recoveredExecuting.completedAt);
    }

    private static final class Harness {
        private final InMemoryRunStore runStore = new InMemoryRunStore();
        private final InMemoryEvaluationStore evalStore = new InMemoryEvaluationStore();
        private final EvalTrialExecutor trialExecutor = new EvalTrialExecutor();
        private final EvalGradingExecutor gradingExecutor = new EvalGradingExecutor();
        private final EvalSchedulerJob schedulerJob = new EvalSchedulerJob();
        private final EvalRunEntity run;

        private Harness() {
            var now = ZonedDateTime.now();
            run = new EvalRunEntity();
            run.id = "run-1";
            run.evaluationId = "eval-1";
            run.actorId = "owner";
            run.specId = "spec-1";
            run.snapshotId = "snap-1";
            run.status = EvalEnums.RunStatus.RUNNING;
            run.plannedTrials = 1;
            run.deadlineAt = now.plusHours(1);
            run.createdAt = now;
            runStore.runs.put(run.id, run);
            runStore.trials.put("trial-1", newTrial("trial-1", 0));

            var spec = new EvalSpecEntity();
            spec.id = "spec-1";
            spec.evaluationId = "eval-1";
            spec.datasetRevisionId = "data-1";
            spec.graderSuiteId = "suite-1";
            spec.bodyJson = "{\"datasetRevisionId\":\"data-1\",\"graderSuiteId\":\"suite-1\",\"profile\":\"OFFLINE_TEXT\","
                + "\"repetitions\":1,\"agentConcurrency\":2,\"trialDeadlineSeconds\":60,\"trialMaxTurns\":5,"
                + "\"runDeadlineSeconds\":300,\"defaultEvaluationClock\":\"2026-01-01T00:00:00Z\",\"split\":\"DEV\",\"caseIds\":[\"c1\"]}";
            evalStore.specs.put(spec.id, spec);

            var snapshot = new CandidateSnapshotEntity();
            snapshot.id = "snap-1";
            snapshot.evaluationId = "eval-1";
            snapshot.snapshotJson = "{\"agentId\":\"agent-1\",\"name\":\"a\",\"definitionType\":\"AGENT\",\"systemPrompt\":\"hi\"}";
            evalStore.snapshots.put(snapshot.id, snapshot);

            var evalCase = new EvalCaseEntity();
            evalCase.id = "case-row-1";
            evalCase.datasetRevisionId = "data-1";
            evalCase.caseId = "c1";
            evalCase.bodyJson = "{\"caseId\":\"c1\",\"input\":{\"text\":\"answer\"},\"reference\":{\"output\":\"42\"},"
                + "\"environment\":{\"clock\":\"2026-06-01T10:00:00Z\"}}";
            evalStore.cases.add(evalCase);

            var suite = new GraderSuiteEntity();
            suite.id = "suite-1";
            suite.evaluationId = "eval-1";
            suite.bodyJson = "{\"graders\":[{\"id\":\"exact\",\"kind\":\"EXACT\",\"required\":true,\"mode\":\"BOOLEAN\"}]}";
            evalStore.suites.put(suite.id, suite);
        }

        private void wire(EvalAgentRunGateway gateway) {
            var runService = mock(EvalRunService.class);
            trialExecutor.runStore = runStore;
            trialExecutor.evaluationStore = evalStore;
            trialExecutor.gateway = gateway;
            trialExecutor.runService = runService;

            gradingExecutor.runStore = runStore;
            gradingExecutor.evaluationStore = evalStore;
            gradingExecutor.graderEngine = new EvalGraderEngine();
            gradingExecutor.runService = runService;

            schedulerJob.runStore = runStore;
            schedulerJob.evaluationStore = evalStore;
            schedulerJob.trialExecutor = trialExecutor;
            schedulerJob.gradingExecutor = gradingExecutor;
            schedulerJob.runService = runService;
            schedulerJob.gateway = gateway;
        }

        private EvalTrialEntity newTrial(String id, int repetition) {
            var trial = new EvalTrialEntity();
            trial.id = id;
            trial.runId = "run-1";
            trial.caseId = "c1";
            trial.caseHash = "hash";
            trial.repetitionIndex = repetition;
            trial.split = "DEV";
            trial.weight = 1.0;
            trial.status = EvalEnums.TrialStatus.PENDING;
            trial.generation = 0;
            trial.createdAt = ZonedDateTime.now();
            return trial;
        }
    }

    private static final class InMemoryRunStore implements EvalRunStore {
        private final Map<String, EvalRunEntity> runs = new LinkedHashMap<>();
        private final Map<String, EvalTrialEntity> trials = new LinkedHashMap<>();
        private final List<EvalAttemptEntity> attempts = new ArrayList<>();
        private final List<EvalGradingEntity> gradings = new ArrayList<>();

        @Override
        public void insertRun(EvalRunEntity run) {
            runs.put(run.id, run);
        }

        @Override
        public Optional<EvalRunEntity> getRun(String id) {
            return Optional.ofNullable(runs.get(id));
        }

        @Override
        public Optional<EvalRunEntity> findByRequestKey(String evaluationId, String actorId, String requestKey) {
            return Optional.empty();
        }

        @Override
        public List<EvalRunEntity> listRuns(String evaluationId, int offset, int limit) {
            return List.of();
        }

        @Override
        public long countRuns(String evaluationId) {
            return runs.size();
        }

        @Override
        public List<EvalRunEntity> listActiveRuns(ZonedDateTime now) {
            return runs.values().stream().filter(r -> r.completedAt == null).toList();
        }

        @Override
        public boolean markRunRunning(String runId, ZonedDateTime startedAt) {
            return true;
        }

        @Override
        public boolean requestCancel(String runId, String actorId, ZonedDateTime now) {
            return true;
        }

        @Override
        public boolean markRunBudgetExhausted(String runId) {
            return true;
        }

        @Override
        public boolean finishRun(String runId, EvalRunEntity status, ZonedDateTime completedAt) {
            return true;
        }

        @Override
        public boolean updateRunCounts(String runId, int started, int succeeded, int failed, int unmeasured) {
            return true;
        }

        @Override
        public boolean refreshRunCounts(String runId) {
            return true;
        }

        @Override
        public boolean updateRunReport(String runId, String reportJson, int succeeded, int failed, int unmeasured) {
            return true;
        }

        @Override
        public void insertTrials(List<EvalTrialEntity> list) {
            for (var item : list) trials.put(item.id, item);
        }

        @Override
        public Optional<EvalTrialEntity> getTrial(String id) {
            var trial = trials.get(id);
            return trial == null ? Optional.empty() : Optional.of(copyTrial(trial));
        }

        @Override
        public List<EvalTrialEntity> listTrials(String runId, String status, String caseId, String taskResult, int offset, int limit) {
            return List.of();
        }

        @Override
        public List<EvalTrialEntity> listAllTrials(String runId) {
            return trials.values().stream().map(this::copyTrial).toList();
        }

        @Override
        public long countTrials(String runId, String status, String caseId, String taskResult) {
            return trials.size();
        }

        @Override
        public List<EvalTrialEntity> findClaimable(String runId, int limit, ZonedDateTime now) {
            return trials.values().stream()
                .filter(t -> t.status == EvalEnums.TrialStatus.PENDING)
                .limit(limit)
                .map(this::copyTrial)
                .toList();
        }

        @Override
        public List<EvalTrialEntity> listActiveTrials(String runId) {
            return trials.values().stream()
                .filter(t -> t.status != EvalEnums.TrialStatus.PENDING && t.status != EvalEnums.TrialStatus.FINAL)
                .map(this::copyTrial)
                .toList();
        }

        @Override
        public List<EvalTrialEntity> listTrialsByStatus(String runId, EvalEnums.TrialStatus status, int limit) {
            return trials.values().stream().filter(t -> t.status == status).limit(limit).map(this::copyTrial).toList();
        }

        @Override
        public List<EvalTrialEntity> findExpiredLeases(ZonedDateTime now, int limit) {
            return trials.values().stream()
                .filter(t -> t.status != EvalEnums.TrialStatus.PENDING
                    && t.status != EvalEnums.TrialStatus.EXECUTION_TERMINAL
                    && t.status != EvalEnums.TrialStatus.FINAL
                    && t.leaseUntil != null && !t.leaseUntil.isAfter(now))
                .limit(limit)
                .map(this::copyTrial)
                .toList();
        }

        @Override
        public int countActiveTrials(String runId) {
            return listActiveTrials(runId).size();
        }

        @Override
        public int countExecutingTrials(String runId) {
            return (int) trials.values().stream()
                .filter(t -> t.status == EvalEnums.TrialStatus.LEASED
                    || t.status == EvalEnums.TrialStatus.PREPARING
                    || t.status == EvalEnums.TrialStatus.EXECUTING)
                .count();
        }

        @Override
        public int countTrialsByRun(String runId) {
            return trials.size();
        }

        @Override
        public int countFinalTrials(String runId) {
            return (int) trials.values().stream().filter(t -> t.status == EvalEnums.TrialStatus.FINAL).count();
        }

        @Override
        public boolean claimTrial(String id, int generation, String owner, ZonedDateTime leaseUntil) {
            var trial = trials.get(id);
            if (trial == null || trial.status != EvalEnums.TrialStatus.PENDING || !trial.generation.equals(generation)) {
                return false;
            }
            trial.status = EvalEnums.TrialStatus.LEASED;
            trial.owner = owner;
            trial.leaseUntil = leaseUntil;
            trial.generation = generation + 1;
            return true;
        }

        @Override
        public boolean markTrialExecuting(String id, int generation, String agentRunId, String dispatchToken,
                                          ZonedDateTime startedAt, ZonedDateTime leaseUntil) {
            var trial = trials.get(id);
            if (trial == null || !trial.generation.equals(generation)) return false;
            trial.status = EvalEnums.TrialStatus.EXECUTING;
            trial.agentRunId = agentRunId;
            trial.dispatchToken = dispatchToken;
            trial.startedAt = startedAt;
            trial.leaseUntil = leaseUntil;
            return true;
        }

        @Override
        public boolean attachAgentRun(String id, int generation, String agentRunId) {
            var trial = trials.get(id);
            if (trial == null || !trial.generation.equals(generation)) return false;
            trial.agentRunId = agentRunId;
            return true;
        }

        @Override
        public boolean markTrialStatus(String id, int generation, String status) {
            var trial = trials.get(id);
            if (trial == null || !trial.generation.equals(generation)) return false;
            trial.status = EvalEnums.TrialStatus.valueOf(status);
            return true;
        }

        @Override
        public boolean markTrialExecutionTerminal(EvalTrialEntity updated) {
            var trial = trials.get(updated.id);
            if (trial == null || trial.status != EvalEnums.TrialStatus.EXECUTING) return false;
            trial.status = EvalEnums.TrialStatus.EXECUTION_TERMINAL;
            trial.executionResult = updated.executionResult;
            trial.actualOutput = updated.actualOutput;
            trial.traceJson = updated.traceJson;
            trial.artifactsJson = updated.artifactsJson;
            trial.usageJson = updated.usageJson;
            trial.error = updated.error;
            trial.stopConfirmedAt = updated.stopConfirmedAt;
            trial.leaseUntil = updated.leaseUntil;
            return true;
        }

        @Override
        public boolean claimTrialForGrading(String id, int generation, String owner, ZonedDateTime leaseUntil) {
            var trial = trials.get(id);
            if (trial == null || trial.status != EvalEnums.TrialStatus.EXECUTION_TERMINAL
                || !trial.generation.equals(generation)) {
                return false;
            }
            trial.status = EvalEnums.TrialStatus.GRADING;
            trial.owner = owner;
            trial.leaseUntil = leaseUntil;
            trial.generation = generation + 1;
            return true;
        }

        @Override
        public boolean resetExpiredGradingLease(String id, int generation, ZonedDateTime leaseUntil) {
            var trial = trials.get(id);
            if (trial == null || trial.status != EvalEnums.TrialStatus.GRADING || !trial.generation.equals(generation)) {
                return false;
            }
            trial.status = EvalEnums.TrialStatus.EXECUTION_TERMINAL;
            trial.owner = null;
            trial.leaseUntil = leaseUntil;
            trial.generation = generation + 1;
            return true;
        }

        @Override
        public boolean completeTrial(EvalTrialEntity updated) {
            var trial = trials.get(updated.id);
            if (trial == null || trial.status == EvalEnums.TrialStatus.FINAL) return false;
            trial.status = EvalEnums.TrialStatus.FINAL;
            trial.executionResult = updated.executionResult;
            trial.taskResult = updated.taskResult;
            trial.gradingJson = updated.gradingJson;
            trial.error = updated.error;
            trial.completedAt = updated.completedAt;
            return true;
        }

        @Override
        public boolean resetExpiredLease(String id, int generation, ZonedDateTime leaseUntil) {
            return true;
        }

        @Override
        public boolean markPendingNotExecuted(String runId, ZonedDateTime completedAt) {
            return true;
        }

        @Override
        public void insertAttempt(EvalAttemptEntity attempt) {
            attempts.add(attempt);
        }

        @Override
        public void updateAttempt(EvalAttemptEntity attempt) {
        }

        @Override
        public List<EvalAttemptEntity> listAttempts(String trialId) {
            return attempts.stream().filter(a -> trialId.equals(a.trialId)).toList();
        }

        @Override
        public void insertGrading(EvalGradingEntity grading) {
            gradings.add(grading);
        }

        @Override
        public Optional<EvalGradingEntity> findLatestGrading(String trialId) {
            return Optional.empty();
        }

        @Override
        public List<EvalGradingEntity> listGradings(String trialId) {
            return List.of();
        }

        @Override
        public boolean chooseBaseline(String evaluationId, String baselineRunId, int expectedGeneration, int newGeneration,
                                      BaselineHistoryEntity history) {
            return false;
        }

        @Override
        public List<BaselineHistoryEntity> listBaselineHistory(String evaluationId) {
            return List.of();
        }

        @Override
        public List<EvalRunEntity> findRunsForEvaluation(String evaluationId, List<String> runIds) {
            return List.of();
        }

        private EvalTrialEntity copyTrial(EvalTrialEntity source) {
            return JsonUtil.fromJson(EvalTrialEntity.class, JsonUtil.toJson(source));
        }
    }

    private static final class InMemoryEvaluationStore implements EvaluationStore {
        private final Map<String, EvalSpecEntity> specs = new LinkedHashMap<>();
        private final Map<String, CandidateSnapshotEntity> snapshots = new LinkedHashMap<>();
        private final Map<String, GraderSuiteEntity> suites = new LinkedHashMap<>();
        private final List<EvalCaseEntity> cases = new ArrayList<>();

        @Override
        public Optional<EvaluationEntity> getEvaluation(String id) {
            return Optional.empty();
        }

        @Override
        public void insertEvaluation(EvaluationEntity evaluation) {
        }

        @Override
        public boolean replaceEvaluation(EvaluationEntity evaluation) {
            return false;
        }

        @Override
        public List<EvaluationEntity> listEvaluations(String ownerId, boolean all, String agentId, int offset, int limit) {
            return List.of();
        }

        @Override
        public long countEvaluations(String ownerId, boolean all, String agentId) {
            return 0;
        }

        @Override
        public boolean archiveEvaluation(String id) {
            return false;
        }

        @Override
        public int nextDatasetRevision(String evaluationId) {
            return 0;
        }

        @Override
        public void insertDatasetRevision(DatasetRevisionEntity revision) {
        }

        @Override
        public Optional<DatasetRevisionEntity> getDatasetRevision(String evaluationId, int revision) {
            return Optional.empty();
        }

        @Override
        public Optional<DatasetRevisionEntity> getDatasetRevisionById(String id) {
            return Optional.empty();
        }

        @Override
        public List<DatasetRevisionEntity> listDatasetRevisions(String evaluationId) {
            return List.of();
        }

        @Override
        public void insertCases(List<EvalCaseEntity> list) {
        }

        @Override
        public List<EvalCaseEntity> listCases(String datasetRevisionId, String split, int offset, int limit) {
            return List.of();
        }

        @Override
        public long countCases(String datasetRevisionId, String split) {
            return 0;
        }

        @Override
        public List<EvalCaseEntity> listCasesByIds(String datasetRevisionId, List<String> caseIds) {
            return cases.stream().filter(c -> caseIds.contains(c.caseId)).toList();
        }

        @Override
        public long countCasesBySplit(String datasetRevisionId, String split) {
            return 0;
        }

        @Override
        public int nextGraderSuiteRevision(String evaluationId) {
            return 0;
        }

        @Override
        public void insertGraderSuite(GraderSuiteEntity suite) {
        }

        @Override
        public Optional<GraderSuiteEntity> getGraderSuite(String evaluationId, int revision) {
            return Optional.empty();
        }

        @Override
        public Optional<GraderSuiteEntity> getGraderSuiteById(String id) {
            return Optional.ofNullable(suites.get(id));
        }

        @Override
        public List<GraderSuiteEntity> listGraderSuites(String evaluationId) {
            return List.of();
        }

        @Override
        public int nextSpecRevision(String evaluationId) {
            return 0;
        }

        @Override
        public void insertSpec(EvalSpecEntity spec) {
        }

        @Override
        public Optional<EvalSpecEntity> getSpec(String evaluationId, int revision) {
            return Optional.empty();
        }

        @Override
        public Optional<EvalSpecEntity> getSpecById(String id) {
            return Optional.ofNullable(specs.get(id));
        }

        @Override
        public List<EvalSpecEntity> listSpecs(String evaluationId) {
            return List.of();
        }

        @Override
        public Optional<EvalSpecEntity> findSpecByFingerprint(String evaluationId, String fingerprint) {
            return Optional.empty();
        }

        @Override
        public void insertSnapshot(CandidateSnapshotEntity snapshot) {
        }

        @Override
        public Optional<CandidateSnapshotEntity> getSnapshot(String id) {
            return Optional.ofNullable(snapshots.get(id));
        }

        @Override
        public List<CandidateSnapshotEntity> listSnapshots(String evaluationId) {
            return List.of();
        }
    }
}
