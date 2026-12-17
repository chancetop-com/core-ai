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
import ai.core.server.evaluation.domain.EvalTrialTurnEntity;
import ai.core.server.evaluation.domain.EvaluationEntity;
import ai.core.server.evaluation.domain.GraderSuiteEntity;
import ai.core.server.evaluation.grading.EvalGraderEngine;
import ai.core.server.evaluation.simulator.EvalSimulatorException;
import ai.core.server.evaluation.simulator.EvalUserSimulator;
import ai.core.server.evaluation.simulator.SimulatorDecision;
import ai.core.server.evaluation.simulator.SimulatorInput;
import ai.core.server.evaluation.store.EvalRunStore;
import ai.core.server.evaluation.store.EvaluationStore;
import ai.core.server.gateway.GatewayRoutingEngine;
import ai.core.server.gateway.GatewayTrafficPlane;
import ai.core.server.settings.SystemSettingsService;
import ai.core.utils.JsonUtil;
import org.junit.jupiter.api.Test;

import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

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

    @Test
    void scriptedMultiTurnAdvancesThroughAwaitingNextTurnAndMergesHistory() {
        var harness = new Harness();
        harness.setCaseJson("{\"caseId\":\"c1\",\"input\":{\"mode\":\"SCRIPTED_TURNS\",\"turns\":[\"Turn 1\",\"Turn 2\"]},"
            + "\"reference\":{\"output\":\"Final 42\"}}");
        var gateway = new ScriptedGateway();
        harness.wire(gateway);

        assertTrue(harness.runStore.claimTrial("trial-1", 0, "worker-1", ZonedDateTime.now().plusMinutes(2)));
        harness.trialExecutor.dispatch("trial-1", "worker-1");
        assertEquals(1, gateway.dispatched.size());
        assertEquals("Turn 1", gateway.dispatched.getFirst().input());
        assertNull(gateway.dispatched.getFirst().conversationHistoryJson());

        harness.trialExecutor.reconcileExecuting(harness.run, ZonedDateTime.now());
        var awaiting = harness.runStore.getTrial("trial-1").orElseThrow();
        assertEquals(EvalEnums.TrialStatus.AWAITING_NEXT_TURN, awaiting.status);
        assertEquals(1, awaiting.completedUserTurns);
        assertEquals(1, harness.runStore.countExecutingTrials(harness.run.id));

        assertTrue(harness.runStore.claimNextTurn("trial-1", awaiting.generation, "worker-2", ZonedDateTime.now().plusMinutes(2)));
        harness.trialExecutor.advanceNextTurn("trial-1", "worker-2");
        assertEquals(2, gateway.dispatched.size());
        assertEquals("Turn 2", gateway.dispatched.get(1).input());
        assertNotNull(gateway.dispatched.get(1).conversationHistoryJson());
        assertTrue(gateway.dispatched.get(1).conversationHistoryJson().contains("Need more details"));

        harness.trialExecutor.reconcileExecuting(harness.run, ZonedDateTime.now());
        var terminal = harness.runStore.getTrial("trial-1").orElseThrow();
        assertEquals(EvalEnums.TrialStatus.EXECUTION_TERMINAL, terminal.status);
        assertEquals("SCRIPT_COMPLETED", terminal.conversationStopReason);
        assertEquals("Final 42", terminal.actualOutput);
        assertEquals(2, terminal.turnCount);
        var mergedUsage = JsonUtil.fromJson(EvalBodies.TrialUsage.class, terminal.usageJson);
        assertEquals(30, mergedUsage.inputTokens);
        assertEquals(13, mergedUsage.outputTokens);

        assertTrue(harness.runStore.claimTrialForGrading("trial-1", terminal.generation, "worker-3", ZonedDateTime.now().plusMinutes(2)));
        harness.gradingExecutor.gradeTrial("trial-1", "worker-3");
        var graded = harness.runStore.getTrial("trial-1").orElseThrow();
        assertEquals(EvalEnums.TrialStatus.FINAL, graded.status);
        assertEquals(EvalEnums.TaskResult.SUCCESS, graded.taskResult);
    }

    @Test
    void simulatedScenarioHandlesGoalAbortAndSimulatorLoopSemantics() {
        var harness = new Harness();
        harness.setSimulatedCase("{\"caseId\":\"c1\",\"input\":{\"mode\":\"SIMULATED_SCENARIO\",\"scenario\":{\"starting_prompt\":\"Refund?\",\"conversation_plan\":\"Finish refund\",\"max_user_turns\":5}},\"reference\":{\"output\":\"Done\"}}");
        var gateway = new SingleReplyGateway("Done");
        var simUsage = sampleSimulatorUsage();
        var simulator = mock(EvalUserSimulator.class);
        when(simulator.nextTurn(any(SimulatorInput.class), any(), any()))
            .thenReturn(SimulatorDecision.abort("agent stuck in loop").withUsages(List.of(simUsage)));
        harness.wire(gateway);
        harness.trialExecutor.userSimulator = simulator;

        runTurnOneAndAbort(harness, gateway);
        runSimulatorLoopFailure(harness, simulator, simUsage);
    }

    private void runTurnOneAndAbort(Harness harness, SingleReplyGateway gateway) {
        harness.runStore.claimTrial("trial-1", 0, "worker-1", ZonedDateTime.now().plusMinutes(2));
        harness.trialExecutor.dispatch("trial-1", "worker-1");
        harness.trialExecutor.reconcileExecuting(harness.run, ZonedDateTime.now());
        var awaiting = harness.runStore.getTrial("trial-1").orElseThrow();
        assertEquals(EvalEnums.TrialStatus.AWAITING_NEXT_TURN, awaiting.status);

        harness.runStore.claimNextTurn("trial-1", awaiting.generation, "worker-2", ZonedDateTime.now().plusMinutes(2));
        harness.trialExecutor.advanceNextTurn("trial-1", "worker-2");
        assertEquals(1, gateway.dispatchedCount.get());

        var afterAbort = harness.runStore.getTrial("trial-1").orElseThrow();
        assertEquals(EvalEnums.TrialStatus.EXECUTION_TERMINAL, afterAbort.status);
        assertEquals(EvalEnums.ExecutionResult.SUCCEEDED, afterAbort.executionResult);
        assertEquals("ABORT", afterAbort.conversationStopReason);
        assertTrue(afterAbort.error.contains("agent stuck in loop"));
        assertNotNull(afterAbort.simulatorUsageJson);

        harness.runStore.claimTrialForGrading("trial-1", afterAbort.generation, "worker-3", ZonedDateTime.now().plusMinutes(2));
        harness.gradingExecutor.gradeTrial("trial-1", "worker-3");
        var gradedAbort = harness.runStore.getTrial("trial-1").orElseThrow();
        assertEquals(EvalEnums.TrialStatus.FINAL, gradedAbort.status);
        assertEquals(EvalEnums.TaskResult.SUCCESS, gradedAbort.taskResult);
    }

    private void runSimulatorLoopFailure(Harness harness, EvalUserSimulator simulator, EvalBodies.SimulatorUsage simUsage) {
        var loopTrial = harness.newTrial("trial-loop", 1);
        loopTrial.status = EvalEnums.TrialStatus.PREPARING;
        loopTrial.owner = "worker-loop";
        loopTrial.generation = 2;
        loopTrial.completedUserTurns = 1;
        loopTrial.trialDeadlineAt = ZonedDateTime.now().plusMinutes(5);
        harness.runStore.trials.put(loopTrial.id, loopTrial);
        when(simulator.nextTurn(any(SimulatorInput.class), any(), any()))
            .thenThrow(new EvalSimulatorException(EvalUserSimulator.REASON_SIMULATOR_LOOP, "looped", List.of(simUsage)));

        harness.trialExecutor.advanceNextTurn("trial-loop", "worker-loop");
        var afterLoop = harness.runStore.getTrial("trial-loop").orElseThrow();
        assertEquals(EvalEnums.TrialStatus.FINAL, afterLoop.status);
        assertEquals(EvalEnums.ExecutionResult.PLATFORM_ERROR, afterLoop.executionResult);
        assertEquals(EvalEnums.TaskResult.UNMEASURED, afterLoop.taskResult);
        assertEquals("SIMULATOR_LOOP", afterLoop.conversationStopReason);
    }

    private EvalBodies.SimulatorUsage sampleSimulatorUsage() {
        var simUsage = new EvalBodies.SimulatorUsage();
        simUsage.turnIndex = 2;
        simUsage.model = "sim-model";
        simUsage.inputTokens = 40;
        simUsage.outputTokens = 10;
        simUsage.costUsd = 0.001;
        return simUsage;
    }

    @Test
    void leaseRecoveryAndTurnTransitionPureDecisionsCoverAllMultiTurnBranches() {
        var now = ZonedDateTime.now();

        var preparingTurn1 = new EvalTrialEntity();
        preparingTurn1.status = EvalEnums.TrialStatus.PREPARING;
        preparingTurn1.completedUserTurns = 0;
        assertEquals(EvalSchedulerJob.LeaseRecoveryAction.RESET_TO_PENDING,
            EvalSchedulerJob.decideLeaseRecovery(preparingTurn1, null, now));

        var preparingMidTurnNoRun = new EvalTrialEntity();
        preparingMidTurnNoRun.status = EvalEnums.TrialStatus.PREPARING;
        preparingMidTurnNoRun.completedUserTurns = 2;
        preparingMidTurnNoRun.trialDeadlineAt = now.plusMinutes(5);
        assertEquals(EvalSchedulerJob.LeaseRecoveryAction.RESET_TO_AWAITING_NEXT_TURN,
            EvalSchedulerJob.decideLeaseRecovery(preparingMidTurnNoRun, null, now));

        var dispatchedTurn = new EvalTrialTurnEntity();
        dispatchedTurn.turnIndex = 3;
        dispatchedTurn.agentRunId = "agent-run-already-started";
        assertEquals(EvalSchedulerJob.LeaseRecoveryAction.RECOVER_TO_EXECUTING,
            EvalSchedulerJob.decideLeaseRecovery(preparingMidTurnNoRun, dispatchedTurn, now));

        var preparingPastDeadline = new EvalTrialEntity();
        preparingPastDeadline.status = EvalEnums.TrialStatus.PREPARING;
        preparingPastDeadline.completedUserTurns = 2;
        preparingPastDeadline.trialDeadlineAt = now.minusSeconds(1);
        assertEquals(EvalSchedulerJob.LeaseRecoveryAction.FAIL_DEADLINE_EXCEEDED,
            EvalSchedulerJob.decideLeaseRecovery(preparingPastDeadline, null, now));

        var awaitingExpired = new EvalTrialEntity();
        awaitingExpired.status = EvalEnums.TrialStatus.AWAITING_NEXT_TURN;
        awaitingExpired.leaseUntil = now.minusSeconds(1);
        assertEquals(EvalSchedulerJob.LeaseRecoveryAction.FAIL_DEADLINE_EXCEEDED,
            EvalSchedulerJob.decideLeaseRecovery(awaitingExpired, null, now));

        var keepGoing = EvalTrialExecutor.decideTurnTransition(new EvalTrialExecutor.TurnTransitionInput(
            EvalEnums.InputMode.SIMULATED_SCENARIO, EvalEnums.ExecutionResult.SUCCEEDED,
            EvalEnums.RunStatus.RUNNING, 2, 5, now, now.plusMinutes(2)));
        assertFalse(keepGoing.terminal());

        var maxTurns = EvalTrialExecutor.decideTurnTransition(new EvalTrialExecutor.TurnTransitionInput(
            EvalEnums.InputMode.SIMULATED_SCENARIO, EvalEnums.ExecutionResult.SUCCEEDED,
            EvalEnums.RunStatus.RUNNING, 5, 5, now, now.plusMinutes(2)));
        assertTrue(maxTurns.terminal());
        assertEquals("MAX_USER_TURNS", maxTurns.stopReason());

        var deadlineHit = EvalTrialExecutor.decideTurnTransition(new EvalTrialExecutor.TurnTransitionInput(
            EvalEnums.InputMode.SIMULATED_SCENARIO, EvalEnums.ExecutionResult.SUCCEEDED,
            EvalEnums.RunStatus.RUNNING, 2, 5, now, now.minusSeconds(1)));
        assertTrue(deadlineHit.terminal());
        assertEquals(EvalEnums.ExecutionResult.TIMEOUT, deadlineHit.executionResult());
        assertEquals("DEADLINE_EXCEEDED", deadlineHit.stopReason());
    }

    @Test
    void schedulerRecoversPreparingMidTurnAndExpiredAwaitingNextTurnLeases() {
        var harness = new Harness();
        harness.wire(new EvalAgentRunGateway() {
        });
        harness.runStore.trials.remove("trial-1");
        harness.runStore.runs.clear();

        var now = ZonedDateTime.now();
        seedRecoveryTrials(harness, now);

        harness.schedulerJob.execute(null);

        assertEquals(EvalEnums.TrialStatus.AWAITING_NEXT_TURN,
            harness.runStore.getTrial("t-prep-await").orElseThrow().status);
        var recoveredExec = harness.runStore.getTrial("t-prep-exec").orElseThrow();
        assertEquals(EvalEnums.TrialStatus.EXECUTING, recoveredExec.status);
        assertEquals("agent-run-recovered", recoveredExec.agentRunId);

        var timedOut = harness.runStore.getTrial("t-await-timeout").orElseThrow();
        assertEquals(EvalEnums.TrialStatus.FINAL, timedOut.status);
        assertEquals(EvalEnums.ExecutionResult.TIMEOUT, timedOut.executionResult);
        assertEquals(EvalEnums.TaskResult.FAILURE, timedOut.taskResult);
        assertEquals("DEADLINE_EXCEEDED", timedOut.conversationStopReason);
    }

    private void seedRecoveryTrials(Harness harness, ZonedDateTime now) {
        var prepToAwait = harness.newTrial("t-prep-await", 0);
        prepToAwait.status = EvalEnums.TrialStatus.PREPARING;
        prepToAwait.completedUserTurns = 1;
        prepToAwait.leaseUntil = now.minusSeconds(5);
        prepToAwait.trialDeadlineAt = now.plusMinutes(5);
        harness.runStore.trials.put(prepToAwait.id, prepToAwait);

        var prepToExec = harness.newTrial("t-prep-exec", 1);
        prepToExec.status = EvalEnums.TrialStatus.PREPARING;
        prepToExec.completedUserTurns = 1;
        prepToExec.leaseUntil = now.minusSeconds(5);
        prepToExec.trialDeadlineAt = now.plusMinutes(5);
        harness.runStore.trials.put(prepToExec.id, prepToExec);

        var turn2 = new EvalTrialTurnEntity();
        turn2.id = "turn-2";
        turn2.trialId = prepToExec.id;
        turn2.turnIndex = 2;
        turn2.userMessage = "Next";
        turn2.userSource = "SIMULATED";
        turn2.agentRunId = "agent-run-recovered";
        turn2.createdAt = now.minusSeconds(10);
        harness.runStore.upsertTrialTurn(turn2);

        var awaitingTimeout = harness.newTrial("t-await-timeout", 2);
        awaitingTimeout.status = EvalEnums.TrialStatus.AWAITING_NEXT_TURN;
        awaitingTimeout.completedUserTurns = 2;
        awaitingTimeout.leaseUntil = now.minusSeconds(5);
        awaitingTimeout.trialDeadlineAt = now.minusSeconds(5);
        harness.runStore.trials.put(awaitingTimeout.id, awaitingTimeout);
    }

    @Test
    void specServiceResolvesAndFreezesSimulatorModelAndTemperature() {
        var harness = new Harness();
        harness.setSimulatedCase("{\"caseId\":\"c1\",\"input\":{\"mode\":\"SIMULATED_SCENARIO\",\"scenario\":{\"starting_prompt\":\"Hi\",\"conversation_plan\":\"Plan\"}}}");
        var settings = mock(SystemSettingsService.class);
        var routing = mock(GatewayRoutingEngine.class);
        when(settings.configuredLlmModel()).thenReturn("settings-model");
        when(routing.defaultChatModelId(GatewayTrafficPlane.AGENT)).thenReturn("gateway-model");
        when(settings.llmModel()).thenReturn("legacy-model");

        var evalStore = mock(EvaluationStore.class);
        var dataset = new DatasetRevisionEntity();
        dataset.id = "data-1";
        dataset.evaluationId = "eval-1";
        dataset.contentHash = "hash-1";
        when(evalStore.getDatasetRevisionById("data-1")).thenReturn(Optional.of(dataset));
        when(evalStore.getGraderSuiteById("suite-1")).thenReturn(Optional.of(harness.evalStore.suites.get("suite-1")));
        when(evalStore.listCasesByIds("data-1", List.of("c1"))).thenReturn(harness.evalStore.cases);
        when(evalStore.findSpecByFingerprint(any(), any())).thenReturn(Optional.empty());
        when(evalStore.nextSpecRevision("eval-1")).thenReturn(1);

        var suiteService = mock(EvalGraderSuiteService.class);
        when(suiteService.validateCaseCoverage(any(), any())).thenReturn(List.of());

        var specService = new EvalSpecService();
        specService.evaluationStore = evalStore;
        specService.graderSuiteService = suiteService;
        specService.systemSettingsService = settings;
        specService.gatewayRoutingEngine = routing;

        var eval = new EvaluationEntity();
        eval.id = "eval-1";

        var draftDefault = new EvalSpecDraft("data-1", "suite-1", "OFFLINE_TEXT", 1, 1, 60, 5, 300,
            "DEV", List.of("c1"), null, null, null);
        var created = specService.create(eval, draftDefault, "actor-1");
        var body = JsonUtil.fromJson(EvalBodies.EvalSpecBody.class, created.bodyJson);
        assertEquals("settings-model", body.simulatorModel);
        assertEquals(0.3, body.simulatorTemperature, 1e-9);

        var badTempDraft = new EvalSpecDraft("data-1", "suite-1", "OFFLINE_TEXT", 1, 1, 60, 5, 300,
            "DEV", List.of("c1"), null, "custom-sim", 1.5);
        assertThrows(EvalValidationException.class, () -> specService.create(eval, badTempDraft, "actor-1"));
    }

    private static final class ScriptedGateway extends EvalAgentRunGateway {
        private final List<DispatchRequest> dispatched = new ArrayList<>();
        private final AtomicInteger runCounter = new AtomicInteger();

        @Override
        public String start(DispatchRequest request) {
            dispatched.add(request);
            return "agent-run-" + runCounter.incrementAndGet();
        }

        @Override
        public Optional<Outcome> poll(String agentRunId, int userTurnIndex) {
            if ("agent-run-1".equals(agentRunId)) {
                return Optional.of(new Outcome(EvalEnums.ExecutionResult.SUCCEEDED, "Need more details",
                    "{\"traceId\":\"t-1\",\"turnCount\":1,\"steps\":[{\"stepIndex\":0,\"turnIndex\":0,\"role\":\"user\",\"content\":\"Turn 1\"},{\"stepIndex\":1,\"turnIndex\":0,\"role\":\"assistant\",\"content\":\"Need more details\"}],\"toolCalls\":[]}",
                    null, "{\"inputTokens\":10,\"outputTokens\":5}", null));
            }
            return Optional.of(new Outcome(EvalEnums.ExecutionResult.SUCCEEDED, "Final 42",
                "{\"traceId\":\"t-2\",\"turnCount\":1,\"steps\":[{\"stepIndex\":0,\"turnIndex\":1,\"role\":\"user\",\"content\":\"Turn 2\"},{\"stepIndex\":1,\"turnIndex\":1,\"role\":\"assistant\",\"content\":\"Final 42\"}],\"toolCalls\":[]}",
                null, "{\"inputTokens\":20,\"outputTokens\":8}", null));
        }
    }

    private static final class SingleReplyGateway extends EvalAgentRunGateway {
        private final AtomicInteger dispatchedCount = new AtomicInteger();
        private final String reply;

        SingleReplyGateway(String reply) {
            this.reply = reply;
        }

        @Override
        public String start(DispatchRequest request) {
            return "agent-run-" + dispatchedCount.incrementAndGet();
        }

        @Override
        public Optional<Outcome> poll(String agentRunId, int userTurnIndex) {
            return Optional.of(new Outcome(EvalEnums.ExecutionResult.SUCCEEDED, reply,
                "{\"traceId\":\"t-1\",\"turnCount\":1,\"steps\":[{\"stepIndex\":0,\"turnIndex\":0,\"role\":\"user\",\"content\":\"Refund?\"},{\"stepIndex\":1,\"turnIndex\":0,\"role\":\"assistant\",\"content\":\"" + reply + "\"}],\"toolCalls\":[]}",
                null, "{\"inputTokens\":12,\"outputTokens\":6}", null));
        }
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

        private void setCaseJson(String bodyJson) {
            evalStore.cases.getFirst().bodyJson = bodyJson;
        }

        private void setSimulatedCase(String bodyJson) {
            evalStore.cases.getFirst().bodyJson = bodyJson;
            evalStore.specs.get("spec-1").bodyJson = "{\"datasetRevisionId\":\"data-1\",\"graderSuiteId\":\"suite-1\",\"profile\":\"OFFLINE_TEXT\","
                + "\"repetitions\":1,\"agentConcurrency\":2,\"trialDeadlineSeconds\":60,\"trialMaxTurns\":5,"
                + "\"runDeadlineSeconds\":300,\"defaultEvaluationClock\":\"2026-01-01T00:00:00Z\",\"split\":\"DEV\","
                + "\"caseIds\":[\"c1\"],\"simulatorModel\":\"sim-model\",\"simulatorTemperature\":0.3}";
        }
    }

    private static final class InMemoryRunStore implements EvalRunStore {
        private final Map<String, EvalRunEntity> runs = new LinkedHashMap<>();
        private final Map<String, EvalTrialEntity> trials = new LinkedHashMap<>();
        private final Map<String, Map<Integer, EvalTrialTurnEntity>> turnsByTrial = new LinkedHashMap<>();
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
                    || t.status == EvalEnums.TrialStatus.EXECUTING
                    || t.status == EvalEnums.TrialStatus.AWAITING_NEXT_TURN)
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
            return markTrialExecuting(id, generation,
                new TrialExecutionStart(agentRunId, dispatchToken, startedAt, leaseUntil, null));
        }

        @Override
        public boolean markTrialExecuting(String id, int generation, TrialExecutionStart start) {
            var trial = trials.get(id);
            if (trial == null || !trial.generation.equals(generation)) return false;
            trial.status = EvalEnums.TrialStatus.EXECUTING;
            trial.agentRunId = start.agentRunId();
            trial.dispatchToken = start.dispatchToken();
            if (trial.startedAt == null) trial.startedAt = start.startedAt();
            trial.leaseUntil = start.leaseUntil();
            if (trial.trialDeadlineAt == null && start.trialDeadlineAt() != null) {
                trial.trialDeadlineAt = start.trialDeadlineAt();
            }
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
            if (trial == null || trial.status != EvalEnums.TrialStatus.EXECUTING
                && trial.status != EvalEnums.TrialStatus.PREPARING) {
                return false;
            }
            trial.status = EvalEnums.TrialStatus.EXECUTION_TERMINAL;
            trial.executionResult = updated.executionResult;
            trial.actualOutput = updated.actualOutput;
            trial.turnCount = updated.turnCount;
            if (updated.completedUserTurns != null) trial.completedUserTurns = updated.completedUserTurns;
            if (updated.conversationStopReason != null) trial.conversationStopReason = updated.conversationStopReason;
            trial.traceJson = updated.traceJson;
            trial.artifactsJson = updated.artifactsJson;
            trial.usageJson = updated.usageJson;
            trial.simulatorUsageJson = updated.simulatorUsageJson;
            trial.error = updated.error;
            trial.stopConfirmedAt = updated.stopConfirmedAt;
            trial.leaseUntil = updated.leaseUntil;
            return true;
        }

        @Override
        public boolean recordTurnAndAwaitNext(EvalTrialTurnEntity turn, String trialId, int generation,
                                              int completedUserTurns, ZonedDateTime leaseUntil) {
            var trial = trials.get(trialId);
            if (trial == null || trial.status != EvalEnums.TrialStatus.EXECUTING || !trial.generation.equals(generation)) {
                return false;
            }
            upsertTrialTurn(turn);
            trial.status = EvalEnums.TrialStatus.AWAITING_NEXT_TURN;
            trial.completedUserTurns = completedUserTurns;
            trial.owner = null;
            trial.leaseUntil = leaseUntil;
            trial.generation = generation + 1;
            return true;
        }

        @Override
        public boolean claimNextTurn(String id, int generation, String owner, ZonedDateTime leaseUntil) {
            var trial = trials.get(id);
            if (trial == null || trial.status != EvalEnums.TrialStatus.AWAITING_NEXT_TURN || !trial.generation.equals(generation)) {
                return false;
            }
            trial.status = EvalEnums.TrialStatus.PREPARING;
            trial.owner = owner;
            trial.leaseUntil = leaseUntil;
            trial.generation = generation + 1;
            return true;
        }

        @Override
        public boolean resetExpiredNextTurnLease(String id, int generation, ZonedDateTime leaseUntil) {
            var trial = trials.get(id);
            if (trial == null || trial.status != EvalEnums.TrialStatus.PREPARING || !trial.generation.equals(generation)) {
                return false;
            }
            trial.status = EvalEnums.TrialStatus.AWAITING_NEXT_TURN;
            trial.owner = null;
            trial.leaseUntil = leaseUntil;
            trial.generation = generation + 1;
            return true;
        }

        @Override
        public boolean recoverPreparingToExecuting(String id, int generation, String agentRunId, ZonedDateTime leaseUntil) {
            var trial = trials.get(id);
            if (trial == null || trial.status != EvalEnums.TrialStatus.PREPARING || !trial.generation.equals(generation)) {
                return false;
            }
            trial.status = EvalEnums.TrialStatus.EXECUTING;
            trial.owner = null;
            trial.agentRunId = agentRunId;
            trial.leaseUntil = leaseUntil;
            trial.generation = generation + 1;
            return true;
        }

        @Override
        public boolean markAwaitingNextTurnCancelled(String runId, ZonedDateTime completedAt) {
            boolean changed = false;
            for (var trial : trials.values()) {
                if (runId.equals(trial.runId) && trial.status == EvalEnums.TrialStatus.AWAITING_NEXT_TURN) {
                    trial.status = EvalEnums.TrialStatus.FINAL;
                    trial.executionResult = EvalEnums.ExecutionResult.CANCELLED;
                    trial.taskResult = EvalEnums.TaskResult.UNMEASURED;
                    trial.conversationStopReason = "CANCELLED";
                    trial.completedAt = completedAt;
                    changed = true;
                }
            }
            return changed;
        }

        @Override
        public boolean updateTrialSimulatorUsage(String id, int generation, String simulatorUsageJson) {
            var trial = trials.get(id);
            if (trial == null || !trial.generation.equals(generation) || trial.status == EvalEnums.TrialStatus.FINAL) {
                return false;
            }
            trial.simulatorUsageJson = simulatorUsageJson;
            return true;
        }

        @Override
        public void upsertTrialTurn(EvalTrialTurnEntity turn) {
            turnsByTrial.computeIfAbsent(turn.trialId, k -> new LinkedHashMap<>())
                .put(turn.turnIndex, JsonUtil.fromJson(EvalTrialTurnEntity.class, JsonUtil.toJson(turn)));
        }

        @Override
        public List<EvalTrialTurnEntity> listTrialTurns(String trialId) {
            var map = turnsByTrial.get(trialId);
            if (map == null || map.isEmpty()) return List.of();
            return map.values().stream()
                .sorted(Comparator.comparingInt(t -> t.turnIndex == null ? 0 : t.turnIndex))
                .map(t -> JsonUtil.fromJson(EvalTrialTurnEntity.class, JsonUtil.toJson(t)))
                .toList();
        }

        @Override
        public Optional<EvalTrialTurnEntity> getTrialTurn(String trialId, int turnIndex) {
            var map = turnsByTrial.get(trialId);
            if (map == null) return Optional.empty();
            var found = map.get(turnIndex);
            return found == null ? Optional.empty()
                : Optional.of(JsonUtil.fromJson(EvalTrialTurnEntity.class, JsonUtil.toJson(found)));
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
            if (updated.conversationStopReason != null) trial.conversationStopReason = updated.conversationStopReason;
            trial.gradingJson = updated.gradingJson;
            trial.simulatorUsageJson = updated.simulatorUsageJson;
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
        public Optional<DatasetRevisionEntity> findDatasetRevisionByRequestKey(String evaluationId, String createdBy, String requestKey) {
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
