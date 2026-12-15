package ai.core.server.evaluation.grading.model;

import ai.core.decision.DecisionAnswer;
import ai.core.decision.DecisionException;
import ai.core.decision.DecisionProvider;
import ai.core.decision.DecisionRequest;
import ai.core.decision.DecisionResponse;
import ai.core.decision.DecisionRoute;
import ai.core.decision.DecisionType;
import ai.core.decision.DecisionUsage;
import ai.core.server.evaluation.domain.EvalBodies;
import ai.core.server.evaluation.domain.EvalEnums;
import ai.core.server.evaluation.grading.EvalGraderEngine;
import ai.core.server.evaluation.grading.EvalGraderRegistry;
import ai.core.server.evaluation.grading.GradingContext;
import ai.core.server.trace.service.ModelPricingService;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * @author stephen
 */
class EvalJudgeGradersTest {
    private static final DecisionRoute VALID_ROUTE = new DecisionRoute("openai", "gpt-5-mini", "fp-route-1");
    private static final DecisionUsage USAGE = new DecisionUsage(120, 30);

    @Test
    void routeDriftAndProtocolErrorsAlwaysFailClosedAsErrorNeverFail() {
        var provider = mock(DecisionProvider.class);
        var gateway = new EvalDecisionJudgeGateway();
        gateway.setDecisionProvider(provider);
        var engine = engine(gateway);

        var rubricDef = judgeDef("rubric", EvalEnums.GraderKind.LLM_RUBRIC,
            "{\"modelAlias\":\"judge-fast\",\"rubricPrompt\":\"Be helpful\",\"scale\":\"LIKERT_5\"}",
            "fp-expected");
        var suite = suite(rubricDef);

        when(provider.decide(any(), any())).thenReturn(new DecisionResponse(
            Map.of("rubric_score", scoreAnswer("rubric_score", 4.0)), "gpt-5-mini", USAGE, VALID_ROUTE));
        var driftResult = engine.grade(suite, baseContext()).results.get(0);
        assertEquals(EvalEnums.GradingStatus.ERROR.name(), driftResult.status);
        assertNull(driftResult.verdict);
        assertNull(driftResult.score);
        assertTrue(driftResult.error.contains("ROUTE_DRIFT"));

        when(provider.decide(any(), any())).thenReturn(new DecisionResponse(
            Map.of("rubric_score", scoreAnswer("rubric_score", 4.0)), "gpt-5-mini", USAGE, DecisionRoute.empty()));
        var missingRoute = engine.grade(suite, baseContext()).results.get(0);
        assertEquals(EvalEnums.GradingStatus.ERROR.name(), missingRoute.status);
        assertNull(missingRoute.verdict);

        when(provider.decide(any(), any())).thenReturn(new DecisionResponse(
            Map.of("rubric_score", scoreAnswer("rubric_score", 9.0)), "gpt-5-mini", USAGE,
            new DecisionRoute("openai", "gpt-5-mini", "fp-expected")));
        var outOfRange = engine.grade(suite, baseContext()).results.get(0);
        assertEquals(EvalEnums.GradingStatus.ERROR.name(), outOfRange.status);
        assertNull(outOfRange.score);

        when(provider.decide(any(), any())).thenReturn(new DecisionResponse(
            Map.of("rubric_score", new DecisionAnswer("rubric_score", DecisionType.NOUL, 0.8, null, null, null, null, null)),
            "gpt-5-mini", USAGE, new DecisionRoute("openai", "gpt-5-mini", "fp-expected")));
        var wrongType = engine.grade(suite, baseContext()).results.get(0);
        assertEquals(EvalEnums.GradingStatus.ERROR.name(), wrongType.status);

        when(provider.decide(any(), any())).thenThrow(new DecisionException(504, "TIMEOUT", "upstream timeout"));
        var providerFailure = engine.grade(suite, baseContext()).results.get(0);
        assertEquals(EvalEnums.GradingStatus.ERROR.name(), providerFailure.status);
        assertNull(providerFailure.verdict);
    }

    @Test
    void llmRubricMapsLikert5AndBinaryScalesAndCollectsUsage() {
        var provider = mock(DecisionProvider.class);
        var pricing = mock(ModelPricingService.class);
        when(pricing.resolve(any(), any(), any(), any(), any(), any(), any(), any()))
            .thenReturn(new ModelPricingService.Price(0.0042, "EXACT", "gpt-5-mini", null, null));

        var gateway = new EvalDecisionJudgeGateway();
        gateway.setDecisionProvider(provider);
        gateway.setModelPricingService(pricing);
        var engine = engine(gateway);

        var likertDef = judgeDef("rubric-likert", EvalEnums.GraderKind.LLM_RUBRIC,
            "{\"modelAlias\":\"judge-fast\",\"rubricPrompt\":\"Be concise\",\"scale\":\"LIKERT_5\",\"useCaseRubric\":true}",
            "fp-route-1");
        likertDef.mode = "BOUNDED_SCORE";
        likertDef.passMin = 0.75;
        likertDef.failMax = 0.5;

        double[] expectedScores = {0.0, 0.25, 0.5, 0.75, 1.0};
        for (int level = 0; level <= 4; level++) {
            when(provider.decide(any(), any())).thenReturn(new DecisionResponse(
                Map.of("rubric_score", scoreAnswer("rubric_score", level)), "gpt-5-mini", USAGE, VALID_ROUTE));
            var result = engine.grade(suite(likertDef), baseContext()).results.get(0);
            assertEquals(EvalEnums.GradingStatus.COMPLETED.name(), result.status);
            assertEquals(expectedScores[level], result.score, 1e-9);
            assertNotNull(result.judgeUsage);
            assertEquals(120, result.judgeUsage.inputTokens);
            assertEquals(30, result.judgeUsage.outputTokens);
            assertEquals(0.0042, result.judgeUsage.costUsd, 1e-9);
            assertEquals("fp-route-1", result.judgeUsage.routeFingerprint);
        }

        var binaryDef = judgeDef("rubric-binary", EvalEnums.GraderKind.LLM_RUBRIC,
            "{\"modelAlias\":\"judge-fast\",\"rubricPrompt\":\"Must mention Seattle\",\"scale\":\"BINARY\"}",
            "fp-route-1");
        when(provider.decide(any(), any())).thenReturn(new DecisionResponse(
            Map.of("rubric_verdict", choiceAnswer("rubric_verdict", "PASS", 0.92)), "gpt-5-mini", USAGE, VALID_ROUTE));
        var binaryPass = engine.grade(suite(binaryDef), baseContext()).results.get(0);
        assertEquals(EvalEnums.Verdict.PASS.name(), binaryPass.verdict);
        assertEquals(1.0, binaryPass.score, 1e-9);

        when(provider.decide(any(), any())).thenReturn(new DecisionResponse(
            Map.of("rubric_verdict", choiceAnswer("rubric_verdict", "FAIL", 0.85)), "gpt-5-mini", USAGE, VALID_ROUTE));
        var binaryFail = engine.grade(suite(binaryDef), baseContext()).results.get(0);
        assertEquals(EvalEnums.Verdict.FAIL.name(), binaryFail.verdict);
        assertEquals(0.0, binaryFail.score, 1e-9);
    }

    @Test
    void allBuiltInJudgeGradersScoreWithMockDecisionProvider() {
        var provider = mock(DecisionProvider.class);
        when(provider.decide(any(), any())).thenAnswer(invocation -> {
            var request = invocation.getArgument(0, DecisionRequest.class);
            var questionName = request.questions().get(0).name();
            return new DecisionResponse(
                Map.of(questionName, scoreAnswer(questionName, 3.0)), "gpt-5-mini", USAGE, VALID_ROUTE);
        });
        var gateway = new EvalDecisionJudgeGateway();
        gateway.setDecisionProvider(provider);
        var engine = engine(gateway);

        var toolAcc = judgeDef("tool-acc", EvalEnums.GraderKind.TOOL_CALL_ACCURACY,
            "{\"modelAlias\":\"judge\",\"checkOutputUtilization\":true,\"maxRedundantCalls\":1}", "fp-route-1");
        toolAcc.mode = "BOUNDED_SCORE";
        toolAcc.passMin = 0.75;
        toolAcc.failMax = 0.5;

        var intent = judgeDef("intent", EvalEnums.GraderKind.INTENT_RESOLUTION,
            "{\"modelAlias\":\"judge\"}", "fp-route-1");
        intent.mode = "BOUNDED_SCORE";
        intent.passMin = 0.75;
        intent.failMax = 0.5;

        var adherence = judgeDef("adherence", EvalEnums.GraderKind.TASK_ADHERENCE,
            "{\"modelAlias\":\"judge\"}", "fp-route-1");
        adherence.mode = "BOUNDED_SCORE";
        adherence.passMin = 0.75;
        adherence.failMax = 0.5;

        var grounded = judgeDef("grounded", EvalEnums.GraderKind.GROUNDEDNESS,
            "{\"modelAlias\":\"judge\",\"groundingSource\":\"AUTO\"}", "fp-route-1");
        grounded.mode = "BOUNDED_SCORE";
        grounded.passMin = 0.75;
        grounded.failMax = 0.5;

        var bundle = engine.grade(suite(toolAcc, intent, adherence, grounded), baseContext());
        assertEquals(4, bundle.results.size());
        for (var result : bundle.results) {
            assertEquals(EvalEnums.GradingStatus.COMPLETED.name(), result.status);
            assertEquals(EvalEnums.Verdict.PASS.name(), result.verdict);
            assertEquals(0.75, result.score, 1e-9);
            assertNotNull(result.feedback);
        }

        var captor = ArgumentCaptor.forClass(DecisionRequest.class);
        verify(provider, times(4)).decide(captor.capture(), any());
        var states = captor.getAllValues().stream().map(DecisionRequest::state).toList();
        assertTrue(states.get(0).contains("get_weather"));
        assertTrue(states.get(2).contains("Always answer politely"));
        assertTrue(states.get(3).contains("Seattle temperature is 15C"));
    }

    @Test
    void groundednessValidatesContextDocsRequirement() {
        var grader = new GroundednessGrader(new EvalDecisionJudgeGateway());
        var def = judgeDef("grounded-docs", EvalEnums.GraderKind.GROUNDEDNESS,
            "{\"modelAlias\":\"judge\",\"groundingSource\":\"CONTEXT_DOCS\"}", null);
        var caseWithoutDocs = new EvalBodies.CaseBody();
        caseWithoutDocs.caseId = "c1";
        caseWithoutDocs.reference = new EvalBodies.CaseReference();
        var errors = grader.validateCaseRequirements(def, caseWithoutDocs);
        assertFalse(errors.isEmpty());
    }

    private EvalGraderEngine engine(EvalDecisionJudgeGateway gateway) {
        var engine = new EvalGraderEngine();
        engine.setRegistry(new EvalGraderRegistry(gateway));
        return engine;
    }

    private EvalBodies.GraderSuiteBody suite(EvalBodies.GraderDefinition... defs) {
        var suite = new EvalBodies.GraderSuiteBody();
        suite.graders = List.of(defs);
        return suite;
    }

    private EvalBodies.GraderDefinition judgeDef(String id, EvalEnums.GraderKind kind,
                                                 String configJson, String expectedRoute) {
        var def = new EvalBodies.GraderDefinition();
        def.id = id;
        def.kind = kind.name();
        def.mode = "BOOLEAN";
        def.required = Boolean.TRUE;
        def.defaultApplicable = Boolean.TRUE;
        def.configJson = configJson;
        def.expectedRouteFingerprint = expectedRoute;
        return def;
    }

    private DecisionAnswer scoreAnswer(String name, double score) {
        return new DecisionAnswer(name, DecisionType.SCORE, null, null, score, Map.of(), 0.9, Map.of());
    }

    private DecisionAnswer choiceAnswer(String name, String choice, double prob) {
        return new DecisionAnswer(name, DecisionType.CHOICE, prob, choice, null,
            Map.of("PASS", "PASS".equals(choice) ? prob : 1.0 - prob, "FAIL", "FAIL".equals(choice) ? prob : 1.0 - prob),
            0.9, Map.of());
    }

    private GradingContext baseContext() {
        var evalCase = new EvalBodies.CaseBody();
        evalCase.caseId = "case-1";
        evalCase.input = new EvalBodies.CaseInput();
        evalCase.input.text = "What is the weather in Seattle?";
        evalCase.reference = new EvalBodies.CaseReference();
        evalCase.reference.rubric = "Provide accurate temperature";
        evalCase.reference.contextDocuments = List.of("Seattle temperature is 15C today.");

        var toolCall = new EvalBodies.ToolCallRecord();
        toolCall.toolName = "get_weather";
        toolCall.argsJson = "{\"city\":\"Seattle\"}";
        toolCall.result = "{\"temp\":15}";
        toolCall.status = "MOCKED";

        var trajectory = new EvalBodies.EvalTrajectory();
        trajectory.toolCalls = List.of(toolCall);
        trajectory.turnCount = 1;

        var declared = new EvalBodies.DeclaredTool();
        declared.name = "get_weather";
        declared.description = "Get city weather";

        var snapshot = new EvalBodies.CandidateSnapshotBody();
        snapshot.systemPrompt = "Always answer politely using verified tool data.";
        snapshot.model = "gpt-5-mini";
        snapshot.declaredTools = List.of(declared);

        return new GradingContext(evalCase, snapshot, EvalEnums.ExecutionResult.SUCCEEDED,
            "Seattle is 15C.", trajectory, null, null, null, "suite-1");
    }
}
