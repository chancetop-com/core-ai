package ai.core.server.evaluation.simulator;

import ai.core.llm.LLMProvider;
import ai.core.llm.LLMProviderConfig;
import ai.core.llm.LLMProviders;
import ai.core.llm.domain.CaptionImageRequest;
import ai.core.llm.domain.CaptionImageResponse;
import ai.core.llm.domain.Choice;
import ai.core.llm.domain.CompletionRequest;
import ai.core.llm.domain.CompletionResponse;
import ai.core.llm.domain.EmbeddingRequest;
import ai.core.llm.domain.EmbeddingResponse;
import ai.core.llm.domain.FinishReason;
import ai.core.llm.domain.Message;
import ai.core.llm.domain.RerankingRequest;
import ai.core.llm.domain.RerankingResponse;
import ai.core.llm.domain.RoleType;
import ai.core.llm.domain.Usage;
import ai.core.llm.streaming.StreamingCallback;
import ai.core.server.evaluation.domain.CandidateSnapshotEntity;
import ai.core.server.evaluation.domain.EvalBodies;
import ai.core.server.evaluation.domain.EvalCaseEntity;
import ai.core.server.evaluation.domain.EvalEnums;
import ai.core.server.evaluation.domain.EvalRunEntity;
import ai.core.server.evaluation.domain.EvalSpecEntity;
import ai.core.server.evaluation.domain.EvalTrialEntity;
import ai.core.server.evaluation.domain.EvalTrialTurnEntity;
import ai.core.server.evaluation.domain.GraderSuiteEntity;
import ai.core.server.evaluation.grading.EvalGrader;
import ai.core.server.evaluation.grading.EvalGraderEngine;
import ai.core.server.evaluation.grading.EvalGraderRegistry;
import ai.core.server.evaluation.grading.GradingContext;
import ai.core.server.evaluation.grading.model.EvalDecisionJudgeGateway;
import ai.core.server.evaluation.service.EvalAgentRunGateway;
import ai.core.server.evaluation.service.EvalGraderSuiteService;
import ai.core.server.evaluation.service.EvalRunService;
import ai.core.server.evaluation.service.EvalTrialExecutor;
import ai.core.server.evaluation.store.EvalRunStore;
import ai.core.server.evaluation.store.EvaluationStore;
import ai.core.utils.JsonUtil;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Modifier;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Enforces structural and runtime oracle isolation for {@link EvalUserSimulator} and {@link SimulatorInput}.
 *
 * @author stephen
 */
class EvalUserSimulatorIsolationTest {
    private static final Set<Class<?>> FORBIDDEN_TYPES = Set.of(
        EvalBodies.CaseBody.class,
        EvalBodies.CaseReference.class,
        EvalBodies.GraderSuiteBody.class,
        EvalBodies.GraderDefinition.class,
        EvalBodies.EvalTrajectory.class,
        GradingContext.class,
        EvalGrader.class,
        EvalGraderEngine.class,
        EvalGraderRegistry.class,
        EvalGraderSuiteService.class,
        EvalDecisionJudgeGateway.class,
        EvaluationStore.class,
        EvalRunStore.class
    );

    @Test
    void reflectionForbidsOracleGraderAndStoreTypesInSimulatorAndInput() {
        assertNoForbiddenTypes(SimulatorInput.class);
        assertNoForbiddenTypes(EvalUserSimulator.class);
    }

    @Test
    void canaryTokensInReferenceAndGraderSuiteNeverLeakIntoSimulatorPrompt() {
        var canaries = List.of(
            "CANARY_REF_OUTPUT_991",
            "CANARY_REF_TOOL_992",
            "CANARY_REF_ASSERTION_993",
            "CANARY_REF_CONTEXT_994",
            "CANARY_REF_RUBRIC_995",
            "CANARY_GRADER_RUBRIC_996"
        );
        var caseBody = buildCanaryCase(canaries);
        var suiteBody = buildCanarySuite(canaries.get(5));
        assertNotNull(suiteBody);

        var captured = new ArrayList<String>();
        var executor = buildExecutorForCanaryTest(caseBody, suiteBody, captured);
        executor.advanceNextTurn("trial-1", "worker-1");

        assertFalse(captured.isEmpty());
        var serializedRequest = captured.getFirst();
        for (var canary : canaries) {
            assertFalse(serializedRequest.contains(canary), "oracle canary leaked into simulator request: " + canary);
        }
        assertFalse(serializedRequest.contains("SECRET_SYSTEM_PROMPT"));
        assertFalse(serializedRequest.contains("CANARY_MOCK_RESPONSE"));
    }

    private EvalTrialExecutor buildExecutorForCanaryTest(EvalBodies.CaseBody caseBody, EvalBodies.GraderSuiteBody suiteBody,
                                                         List<String> captured) {
        var providers = new LLMProviders();
        providers.addProvider("capture", new CapturingLLMProvider(captured));
        providers.setDefaultProviderId("capture");

        var simulator = new EvalUserSimulator();
        simulator.setLlmProviders(providers);
        simulator.setSleeper(ms -> {
        });

        var executor = new EvalTrialExecutor();
        executor.setEvaluationStore(mockEvaluationStore(caseBody, suiteBody));
        executor.setRunStore(mockRunStore());
        executor.setGateway(mock(EvalAgentRunGateway.class));
        executor.setRunService(mock(EvalRunService.class));
        executor.setUserSimulator(simulator);
        return executor;
    }

    private EvaluationStore mockEvaluationStore(EvalBodies.CaseBody caseBody, EvalBodies.GraderSuiteBody suiteBody) {
        var evalStore = mock(EvaluationStore.class);
        var spec = new EvalSpecEntity();
        spec.id = "spec-1";
        spec.bodyJson = "{\"datasetRevisionId\":\"ds-1\",\"graderSuiteId\":\"suite-1\",\"profile\":\"MOCK_TOOLS\","
            + "\"repetitions\":1,\"agentConcurrency\":1,\"trialDeadlineSeconds\":120,\"trialMaxTurns\":5,"
            + "\"runDeadlineSeconds\":300,\"defaultEvaluationClock\":\"2026-01-01T00:00:00Z\",\"split\":\"DEV\","
            + "\"caseIds\":[\"c-iso\"],\"simulatorModel\":\"sim-model\",\"simulatorTemperature\":0.3}";
        when(evalStore.getSpecById("spec-1")).thenReturn(Optional.of(spec));

        var snapshot = new CandidateSnapshotEntity();
        snapshot.id = "snap-1";
        snapshot.snapshotJson = "{\"agentId\":\"a1\",\"model\":\"gpt-5-mini\",\"systemPrompt\":\"SECRET_SYSTEM_PROMPT\"}";
        when(evalStore.getSnapshot("snap-1")).thenReturn(Optional.of(snapshot));

        var evalCase = new EvalCaseEntity();
        evalCase.caseId = "c-iso";
        evalCase.bodyJson = JsonUtil.toJson(caseBody);
        when(evalStore.listCasesByIds("ds-1", List.of("c-iso"))).thenReturn(List.of(evalCase));

        var suite = new GraderSuiteEntity();
        suite.id = "suite-1";
        suite.bodyJson = JsonUtil.toJson(suiteBody);
        when(evalStore.getGraderSuiteById("suite-1")).thenReturn(Optional.of(suite));
        return evalStore;
    }

    private EvalRunStore mockRunStore() {
        var runStore = mock(EvalRunStore.class);
        var now = ZonedDateTime.now();
        var run = new EvalRunEntity();
        run.id = "run-1";
        run.actorId = "actor-1";
        run.specId = "spec-1";
        run.snapshotId = "snap-1";
        run.status = EvalEnums.RunStatus.RUNNING;
        run.deadlineAt = now.plusHours(1);
        when(runStore.getRun("run-1")).thenReturn(Optional.of(run));

        var trial = new EvalTrialEntity();
        trial.id = "trial-1";
        trial.runId = "run-1";
        trial.caseId = "c-iso";
        trial.status = EvalEnums.TrialStatus.PREPARING;
        trial.owner = "worker-1";
        trial.generation = 2;
        trial.completedUserTurns = 1;
        trial.trialDeadlineAt = now.plusMinutes(5);
        trial.startedAt = now.minusSeconds(10);
        when(runStore.getTrial("trial-1")).thenReturn(Optional.of(trial));

        var turn1 = new EvalTrialTurnEntity();
        turn1.id = "turn-1";
        turn1.trialId = "trial-1";
        turn1.turnIndex = 1;
        turn1.userMessage = "I want to return my order.";
        turn1.agentOutput = "Sure, what is your order number?";
        when(runStore.getTrialTurn("trial-1", 2)).thenReturn(Optional.empty());
        when(runStore.listTrialTurns("trial-1")).thenReturn(List.of(turn1));
        when(runStore.markTrialExecutionTerminal(any())).thenReturn(Boolean.TRUE);
        when(runStore.updateTrialSimulatorUsage(anyString(), anyInt(), any())).thenReturn(Boolean.TRUE);
        when(runStore.listAttempts("trial-1")).thenReturn(List.of());
        return runStore;
    }

    private void assertNoForbiddenTypes(Class<?> target) {
        for (var field : target.getDeclaredFields()) {
            assertFalse(FORBIDDEN_TYPES.contains(field.getType()),
                target.getSimpleName() + " field " + field.getName() + " uses forbidden type " + field.getType().getName());
        }
        for (var ctor : target.getDeclaredConstructors()) {
            for (var param : ctor.getParameterTypes()) {
                assertFalse(FORBIDDEN_TYPES.contains(param),
                    target.getSimpleName() + " constructor uses forbidden type " + param.getName());
            }
        }
        for (var method : target.getDeclaredMethods()) {
            if (Modifier.isPrivate(method.getModifiers())) continue;
            for (var param : method.getParameterTypes()) {
                assertFalse(FORBIDDEN_TYPES.contains(param),
                    target.getSimpleName() + "." + method.getName() + " uses forbidden type " + param.getName());
            }
        }
    }

    private EvalBodies.CaseBody buildCanaryCase(List<String> canaries) {
        var caseBody = new EvalBodies.CaseBody();
        caseBody.caseId = "c-iso";
        caseBody.input = new EvalBodies.CaseInput();
        caseBody.input.mode = EvalEnums.InputMode.SIMULATED_SCENARIO.name();
        caseBody.input.scenario = new EvalBodies.ConversationScenario();
        caseBody.input.scenario.startingPrompt = "I want to return my order.";
        caseBody.input.scenario.conversationPlan = "Provide ORD-100 when asked and confirm refund timeline.";
        caseBody.input.scenario.userPersona = "Polite customer";
        caseBody.input.scenario.maxUserTurns = 5;

        caseBody.reference = new EvalBodies.CaseReference();
        caseBody.reference.output = canaries.get(0);
        var tool = new EvalBodies.ExpectedToolCall();
        tool.toolName = canaries.get(1);
        caseBody.reference.trajectory = List.of(tool);
        var assertion = new EvalBodies.EvalAssertion();
        assertion.kind = "JSON_STRING_EQUALS";
        assertion.jsonPointer = "/status";
        assertion.expectedString = canaries.get(2);
        caseBody.reference.assertions = List.of(assertion);
        caseBody.reference.contextDocuments = List.of(canaries.get(3));
        caseBody.reference.rubric = canaries.get(4);

        caseBody.environment = new EvalBodies.CaseEnvironment();
        var mockRule = new EvalBodies.MockToolRule();
        mockRule.toolName = "lookup_order";
        mockRule.response = "CANARY_MOCK_RESPONSE";
        caseBody.environment.mockResponses = List.of(mockRule);
        return caseBody;
    }

    private EvalBodies.GraderSuiteBody buildCanarySuite(String graderCanary) {
        var grader = new EvalBodies.GraderDefinition();
        grader.id = "rubric-1";
        grader.kind = EvalEnums.GraderKind.LLM_RUBRIC.name();
        grader.required = Boolean.TRUE;
        grader.mode = EvalEnums.GraderMode.BOUNDED_SCORE.name();
        grader.configJson = "{\"modelAlias\":\"judge-fast\",\"rubricPrompt\":\"" + graderCanary + "\"}";
        var suite = new EvalBodies.GraderSuiteBody();
        suite.graders = List.of(grader);
        return suite;
    }

    private static final class CapturingLLMProvider extends LLMProvider {
        private final List<String> captured;

        CapturingLLMProvider(List<String> captured) {
            super(new LLMProviderConfig("sim-model", 0.3, null));
            this.captured = captured;
        }

        @Override
        protected CompletionResponse doCompletion(CompletionRequest request) {
            return captureAndRespond(request);
        }

        @Override
        protected CompletionResponse doCompletionStream(CompletionRequest request, StreamingCallback callback) {
            return captureAndRespond(request);
        }

        private CompletionResponse captureAndRespond(CompletionRequest request) {
            captured.add(JsonUtil.toJson(request));
            var choice = Choice.of(FinishReason.STOP, Message.of(RoleType.ASSISTANT, "[GOAL_REACHED]: done"));
            var res = CompletionResponse.of(List.of(choice), new Usage(50, 10, 60));
            res.model = "sim-model";
            return res;
        }

        @Override
        public EmbeddingResponse embeddings(EmbeddingRequest request) {
            throw new UnsupportedOperationException();
        }

        @Override
        public RerankingResponse rerankings(RerankingRequest request) {
            throw new UnsupportedOperationException();
        }

        @Override
        public CaptionImageResponse captionImage(CaptionImageRequest request) {
            throw new UnsupportedOperationException();
        }

        @Override
        public String name() {
            return "capturing";
        }
    }
}
