package ai.core.server.evaluation.service;

import ai.core.server.evaluation.domain.CandidateSnapshotEntity;
import ai.core.server.evaluation.domain.DatasetRevisionEntity;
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
import ai.core.server.evaluation.grading.EvalGraderRegistry;
import ai.core.server.evaluation.grading.model.EvalDecisionJudgeGateway;
import ai.core.server.evaluation.store.EvalAuditStore;
import ai.core.server.evaluation.store.EvalRunStore;
import ai.core.server.evaluation.store.EvaluationStore;
import ai.core.utils.JsonUtil;
import core.framework.web.exception.ConflictException;
import org.junit.jupiter.api.Test;

import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * @author stephen
 */
class EvalRegradeServiceTest {
    @Test
    void regradesTerminalRunWithoutAgentRunnerKeepsSourceImmutableAndAllowsBaselineSelection() {
        var fixture = new Fixture();
        var originalReport = fixture.sourceRun.reportJson;
        var originalTrialJson = JsonUtil.toJson(fixture.trialsByRun.get(fixture.sourceRun.id).get(0));

        var draft = new EvalRegradeService.RegradeDraft(fixture.suiteV2.id, "regrade-req-1", "relaxed-contains");
        var derived = fixture.regradeService.regrade(fixture.evaluation.id, fixture.sourceRun.id, draft, "owner");

        assertEquals(EvalEnums.RunMode.REGRADE, derived.runMode);
        assertEquals(fixture.sourceRun.id, derived.regradeOfRunId);
        assertEquals(fixture.sourceRun.snapshotId, derived.snapshotId);
        assertNotEquals(fixture.sourceRun.id, derived.id);
        verify(fixture.gateway, never()).start(any());

        var same = fixture.regradeService.regrade(fixture.evaluation.id, fixture.sourceRun.id, draft, "owner");
        assertEquals(derived.id, same.id);

        var conflictDraft = new EvalRegradeService.RegradeDraft(fixture.suiteV1.id, "regrade-req-1", "other");
        assertThrows(ConflictException.class,
            () -> fixture.regradeService.regrade(fixture.evaluation.id, fixture.sourceRun.id, conflictDraft, "owner"));

        var derivedTrials = fixture.trialsByRun.get(derived.id);
        assertEquals(1, derivedTrials.size());
        assertEquals(EvalEnums.TrialStatus.EXECUTION_TERMINAL, derivedTrials.get(0).status);

        derivedTrials.get(0).status = EvalEnums.TrialStatus.GRADING;
        derivedTrials.get(0).owner = "worker-1";
        fixture.gradingExecutor.gradeTrial(derivedTrials.get(0).id, "worker-1");
        verify(fixture.gateway, never()).start(any());

        var gradedTrial = fixture.trialsById.get(derivedTrials.get(0).id);
        assertEquals(EvalEnums.TrialStatus.FINAL, gradedTrial.status);
        assertEquals(EvalEnums.TaskResult.SUCCESS, gradedTrial.taskResult);
        assertNotNull(gradedTrial.activeGradingId);
        assertEquals(1, fixture.gradings.size());

        var updatedDerivedRun = fixture.runs.get(derived.id);
        assertEquals(EvalEnums.RunStatus.COMPLETED, updatedDerivedRun.status);
        assertNotNull(updatedDerivedRun.completedAt);
        var derivedReport = fixture.runService.report(fixture.evaluation.id, derived.id, "owner");
        assertEquals(1, derivedReport.success);
        assertEquals(0, derivedReport.failure);

        assertEquals(originalReport, fixture.sourceRun.reportJson);
        assertEquals(originalTrialJson, JsonUtil.toJson(fixture.trialsByRun.get(fixture.sourceRun.id).get(0)));

        var updatedEval = fixture.runService.chooseBaseline(fixture.evaluation.id, derived.id,
            "promote regrade", true, 0, "owner");
        assertEquals(derived.id, updatedEval.baselineRunId);
    }

    @Test
    void rejectsNonTerminalRunAndFreezesJudgeRoutesAndListsFullCatalog() {
        var fixture = new Fixture();
        fixture.sourceRun.status = EvalEnums.RunStatus.RUNNING;
        var draft = new EvalRegradeService.RegradeDraft(fixture.suiteV2.id, "req-bad", null);
        assertThrows(EvalValidationException.class,
            () -> fixture.regradeService.regrade(fixture.evaluation.id, fixture.sourceRun.id, draft, "owner"));

        var judgeGateway = mock(EvalDecisionJudgeGateway.class);
        when(judgeGateway.isAvailable()).thenReturn(Boolean.TRUE);
        when(judgeGateway.currentRouteFingerprint("judge-fast")).thenReturn("fp-frozen-123");

        var suiteEngine = new EvalGraderEngine();
        suiteEngine.setRegistry(new EvalGraderRegistry(judgeGateway));
        var suiteService = new EvalGraderSuiteService();
        suiteService.evaluationStore = fixture.evaluationStore;
        suiteService.graderEngine = suiteEngine;
        suiteService.judgeGateway = judgeGateway;
        var suiteJson = """
            {"graders":[{"id":"r1","kind":"LLM_RUBRIC","required":true,"mode":"BOUNDED_SCORE","passMin":0.75,"failMax":0.5,"configJson":"{\\"modelAlias\\":\\"judge-fast\\",\\"rubricPrompt\\":\\"be accurate\\"}"}]}
            """;
        var created = suiteService.create(fixture.evaluation, suiteJson, "judge-suite", "owner");
        var body = JsonUtil.fromJson(EvalBodies.GraderSuiteBody.class, created.bodyJson);
        assertEquals("fp-frozen-123", body.graders.get(0).expectedRouteFingerprint);

        var receipt = suiteService.test(suiteJson);
        assertTrue(receipt.contains("fp-frozen-123"));

        var catalog = new EvalGraderCatalogService().catalog();
        assertEquals(EvalEnums.GraderKind.values().length, catalog.graders.size());
        assertTrue(catalog.graders.stream().anyMatch(item -> "TRAJECTORY_MATCH".equals(item.kind)));
        assertTrue(catalog.graders.stream().anyMatch(item -> "GROUNDEDNESS".equals(item.kind)));
    }

    private static final class Fixture {
        final EvaluationStore evaluationStore = mock(EvaluationStore.class);
        final EvalRunStore runStore = mock(EvalRunStore.class);
        final EvalAuditStore auditStore = mock(EvalAuditStore.class);
        final EvalAgentRunGateway gateway = mock(EvalAgentRunGateway.class);
        final EvaluationService evaluationService = mock(EvaluationService.class);
        final EvalSpecService specService = new EvalSpecService();
        final EvalReportBuilder reportBuilder = new EvalReportBuilder();
        final EvalRunService runService = new EvalRunService();
        final EvalRegradeService regradeService = new EvalRegradeService();
        final EvalGradingExecutor gradingExecutor = new EvalGradingExecutor();

        final EvaluationEntity evaluation = new EvaluationEntity();
        final DatasetRevisionEntity dataset = new DatasetRevisionEntity();
        final GraderSuiteEntity suiteV1 = new GraderSuiteEntity();
        final GraderSuiteEntity suiteV2 = new GraderSuiteEntity();
        final CandidateSnapshotEntity snapshot = new CandidateSnapshotEntity();
        final EvalRunEntity sourceRun = new EvalRunEntity();

        final Map<String, EvalSpecEntity> specs = new LinkedHashMap<>();
        final Map<String, EvalRunEntity> runs = new LinkedHashMap<>();
        final Map<String, List<EvalTrialEntity>> trialsByRun = new LinkedHashMap<>();
        final Map<String, EvalTrialEntity> trialsById = new LinkedHashMap<>();
        final List<EvalGradingEntity> gradings = new ArrayList<>();
        final AtomicInteger specRev = new AtomicInteger(2);
        final AtomicInteger suiteRev = new AtomicInteger(3);

        Fixture() {
            seedEntities();
            wireMocks();
            wireServices();
        }

        private void seedEntities() {
            seedCatalog();
            seedSpec();
            seedSourceRun();
        }

        private void seedCatalog() {
            evaluation.id = "eval-1";
            evaluation.agentId = "agent-1";
            evaluation.ownerId = "owner";
            evaluation.baselineGeneration = 0;

            dataset.id = "dataset-1";
            dataset.evaluationId = evaluation.id;
            dataset.status = "READY";
            dataset.contentHash = "dataset-fp";

            var evalCase = new EvalCaseEntity();
            evalCase.id = "case-row-1";
            evalCase.datasetRevisionId = dataset.id;
            evalCase.caseId = "c1";
            evalCase.caseHash = "ch1";
            evalCase.split = "DEV";
            evalCase.weight = 1.0;
            evalCase.bodyJson = "{\"caseId\":\"c1\",\"input\":{\"text\":\"2+2?\"},\"reference\":{\"output\":\"4\"}}";

            suiteV1.id = "suite-v1";
            suiteV1.evaluationId = evaluation.id;
            suiteV1.revision = 1;
            suiteV1.fingerprint = "fp-v1";
            suiteV1.bodyJson = "{\"graders\":[{\"id\":\"exact\",\"kind\":\"EXACT\",\"required\":true,\"defaultApplicable\":true,\"mode\":\"BOOLEAN\"}]}";

            suiteV2.id = "suite-v2";
            suiteV2.evaluationId = evaluation.id;
            suiteV2.revision = 2;
            suiteV2.fingerprint = "fp-v2";
            suiteV2.bodyJson = "{\"graders\":[{\"id\":\"contains\",\"kind\":\"CONTAINS\",\"required\":true,\"defaultApplicable\":true,\"mode\":\"BOOLEAN\",\"configJson\":\"{\\\"substrings\\\":[\\\"4\\\"]}\"}]}";

            snapshot.id = "snap-1";
            snapshot.evaluationId = evaluation.id;
            snapshot.snapshotJson = "{\"agentId\":\"agent-1\",\"model\":\"gpt-5-mini\",\"modelVersionPinned\":false}";

            when(evaluationStore.listCases(eq(dataset.id), any(), anyInt(), anyInt())).thenReturn(List.of(evalCase));
            when(evaluationStore.listCasesByIds(eq(dataset.id), any())).thenReturn(List.of(evalCase));
        }

        private void seedSpec() {
            var specV1 = new EvalSpecEntity();
            specV1.id = "spec-v1";
            specV1.evaluationId = evaluation.id;
            specV1.datasetRevisionId = dataset.id;
            specV1.graderSuiteId = suiteV1.id;
            specV1.fingerprint = "spec-fp-1";
            var specBody = new EvalBodies.EvalSpecBody();
            specBody.datasetRevisionId = dataset.id;
            specBody.datasetFingerprint = dataset.contentHash;
            specBody.graderSuiteId = suiteV1.id;
            specBody.profile = "OFFLINE_TEXT";
            specBody.repetitions = 1;
            specBody.agentConcurrency = 2;
            specBody.trialDeadlineSeconds = 120;
            specBody.trialMaxTurns = 10;
            specBody.runDeadlineSeconds = 600;
            specBody.split = "DEV";
            specBody.caseIds = List.of("c1");
            specBody.defaultEvaluationClock = "2026-06-01T00:00:00Z";
            specV1.bodyJson = JsonUtil.toJson(specBody);
            specs.put(specV1.id, specV1);
        }

        private void seedSourceRun() {
            var now = ZonedDateTime.now();
            sourceRun.id = "run-source";
            sourceRun.evaluationId = evaluation.id;
            sourceRun.actorId = "owner";
            sourceRun.requestKey = "source-req";
            sourceRun.requestHash = "source-hash";
            sourceRun.specId = "spec-v1";
            sourceRun.snapshotId = snapshot.id;
            sourceRun.purpose = EvalEnums.Purpose.FORMAL;
            sourceRun.runMode = EvalEnums.RunMode.OFFLINE;
            sourceRun.status = EvalEnums.RunStatus.COMPLETED;
            sourceRun.plannedTrials = 1;
            sourceRun.startedTrials = 1;
            sourceRun.succeededTrials = 0;
            sourceRun.failedTrials = 1;
            sourceRun.unmeasuredTrials = 0;
            sourceRun.reportJson = "{\"plannedTrials\":1,\"success\":0,\"failure\":1,\"unmeasured\":0}";
            sourceRun.createdAt = now.minusMinutes(5);
            sourceRun.startedAt = now.minusMinutes(5);
            sourceRun.completedAt = now.minusMinutes(4);
            runs.put(sourceRun.id, sourceRun);

            seedSourceTrial(now);
        }

        private void seedSourceTrial(ZonedDateTime now) {
            var sourceTrial = new EvalTrialEntity();
            sourceTrial.id = "trial-source-1";
            sourceTrial.runId = sourceRun.id;
            sourceTrial.caseId = "c1";
            sourceTrial.caseHash = "ch1";
            sourceTrial.repetitionIndex = 0;
            sourceTrial.split = "DEV";
            sourceTrial.weight = 1.0;
            sourceTrial.status = EvalEnums.TrialStatus.FINAL;
            sourceTrial.executionResult = EvalEnums.ExecutionResult.SUCCEEDED;
            sourceTrial.taskResult = EvalEnums.TaskResult.FAILURE;
            sourceTrial.actualOutput = "The answer is 4.";
            sourceTrial.traceJson = "{\"traceId\":\"t1\",\"turnCount\":1,\"steps\":[],\"toolCalls\":[]}";
            sourceTrial.startedAt = now.minusMinutes(5);
            sourceTrial.completedAt = now.minusMinutes(4);
            trialsByRun.put(sourceRun.id, new ArrayList<>(List.of(sourceTrial)));
            trialsById.put(sourceTrial.id, sourceTrial);
        }

        private void wireMocks() {
            when(evaluationService.requireRun(evaluation.id, "owner")).thenReturn(evaluation);
            when(evaluationService.requireVisible(evaluation.id, "owner")).thenReturn(evaluation);
            when(evaluationService.requireManage(evaluation.id, "owner")).thenReturn(evaluation);
            when(evaluationStore.getEvaluation(evaluation.id)).thenReturn(Optional.of(evaluation));
            when(evaluationStore.getDatasetRevisionById(dataset.id)).thenReturn(Optional.of(dataset));
            when(evaluationStore.getGraderSuiteById(suiteV1.id)).thenReturn(Optional.of(suiteV1));
            when(evaluationStore.getGraderSuiteById(suiteV2.id)).thenReturn(Optional.of(suiteV2));
            when(evaluationStore.getSnapshot(snapshot.id)).thenReturn(Optional.of(snapshot));
            when(evaluationStore.getSpecById(anyString())).thenAnswer(i -> Optional.ofNullable(specs.get(i.getArgument(0))));
            when(evaluationStore.findSpecByFingerprint(eq(evaluation.id), anyString())).thenReturn(Optional.empty());
            when(evaluationStore.nextSpecRevision(evaluation.id)).thenAnswer(i -> specRev.getAndIncrement());
            when(evaluationStore.nextGraderSuiteRevision(evaluation.id)).thenAnswer(i -> suiteRev.getAndIncrement());
            doAnswer(i -> {
                EvalSpecEntity spec = i.getArgument(0);
                specs.put(spec.id, spec);
                return null;
            }).when(evaluationStore).insertSpec(any());

            when(runStore.getRun(anyString())).thenAnswer(i -> Optional.ofNullable(runs.get(i.getArgument(0))));
            when(runStore.listAllTrials(anyString()))
                .thenAnswer(i -> List.copyOf(trialsByRun.getOrDefault(i.getArgument(0), List.of())));
            when(runStore.getTrial(anyString())).thenAnswer(i -> Optional.ofNullable(trialsById.get(i.getArgument(0))));
            when(runStore.findByRequestKey(eq(evaluation.id), eq("owner"), anyString())).thenAnswer(i -> {
                String key = i.getArgument(2);
                return runs.values().stream().filter(r -> key.equals(r.requestKey)).findFirst();
            });
            doAnswer(i -> {
                EvalRunEntity run = i.getArgument(0);
                runs.put(run.id, run);
                return null;
            }).when(runStore).insertRun(any());
            doAnswer(i -> {
                List<EvalTrialEntity> list = i.getArgument(0);
                for (var t : list) {
                    trialsByRun.computeIfAbsent(t.runId, k -> new ArrayList<>()).add(t);
                    trialsById.put(t.id, t);
                }
                return null;
            }).when(runStore).insertTrials(any());
            doAnswer(i -> {
                gradings.add(i.getArgument(0));
                return null;
            }).when(runStore).insertGrading(any());
            when(runStore.completeTrial(any())).thenAnswer(i -> {
                EvalTrialEntity updated = i.getArgument(0);
                updated.status = EvalEnums.TrialStatus.FINAL;
                trialsById.put(updated.id, updated);
                var list = trialsByRun.get(updated.runId);
                for (int idx = 0; idx < list.size(); idx++) {
                    if (list.get(idx).id.equals(updated.id)) list.set(idx, updated);
                }
                return Boolean.TRUE;
            });
            when(runStore.countFinalTrials(anyString())).thenAnswer(i -> {
                var list = trialsByRun.getOrDefault(i.getArgument(0), List.of());
                return (int) list.stream().filter(t -> t.status == EvalEnums.TrialStatus.FINAL).count();
            });
            when(runStore.finishRun(anyString(), any(), any())).thenAnswer(i -> {
                EvalRunEntity updated = i.getArgument(1);
                runs.put(updated.id, updated);
                return Boolean.TRUE;
            });
            when(runStore.chooseBaseline(eq(evaluation.id), anyString(), anyInt(), anyInt(), any())).thenAnswer(i -> {
                evaluation.baselineRunId = i.getArgument(1);
                evaluation.baselineGeneration = i.getArgument(3);
                return Boolean.TRUE;
            });
        }

        private void wireServices() {
            var registry = new EvalGraderRegistry();
            var engine = new EvalGraderEngine();
            engine.setRegistry(registry);
            var suiteService = new EvalGraderSuiteService();
            suiteService.evaluationStore = evaluationStore;
            suiteService.graderEngine = engine;

            specService.evaluationStore = evaluationStore;
            specService.graderSuiteService = suiteService;

            runService.evaluationService = evaluationService;
            runService.evaluationStore = evaluationStore;
            runService.runStore = runStore;
            runService.specService = specService;
            runService.reportBuilder = reportBuilder;
            runService.gateway = gateway;
            runService.auditStore = auditStore;

            regradeService.evaluationService = evaluationService;
            regradeService.evaluationStore = evaluationStore;
            regradeService.runStore = runStore;
            regradeService.specService = specService;
            regradeService.runService = runService;
            regradeService.auditStore = auditStore;

            gradingExecutor.evaluationStore = evaluationStore;
            gradingExecutor.runStore = runStore;
            gradingExecutor.graderEngine = engine;
            gradingExecutor.runService = runService;
        }
    }
}
