package ai.core.agent.guard;

import ai.core.agent.Agent;
import ai.core.agent.budget.TokenEstimator;
import ai.core.agent.ExecutionContext;
import ai.core.agent.budget.RunBudget;
import ai.core.agent.budget.TokenBudget;
import ai.core.context.CompressionConfig;
import ai.core.decision.DecisionAnswer;
import ai.core.decision.DecisionResponse;
import ai.core.decision.DecisionType;
import ai.core.decision.DecisionUsage;
import ai.core.llm.domain.Choice;
import ai.core.llm.domain.CompletionRequest;
import ai.core.llm.domain.CompletionResponse;
import ai.core.llm.domain.FinishReason;
import ai.core.llm.domain.FunctionCall;
import ai.core.llm.domain.Message;
import ai.core.llm.domain.RoleType;
import ai.core.llm.domain.Usage;
import ai.core.llm.providers.MockLLMProvider;
import ai.core.llm.streaming.StreamingCallback;
import ai.core.sandbox.Sandbox;
import ai.core.tool.ToolCall;
import ai.core.tool.ToolCallResult;
import ai.core.tool.tools.DecideTool;
import ai.core.utils.JsonUtil;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

/**
 * @author Lim Chen
 */
class OutcomeGuardEndToEndTest {
    private static final String SCHEMA = """
        {"type":"object","required":["value"],"properties":{"value":{"type":"integer"}},"additionalProperties":false}
        """;
    private static final String FINAL = "{\"value\":2}";
    private static final String DRAFT = "{\"value\":1}";
    private static final String PASS = "{\"verdict\":\"PASS\",\"failed_criteria\":[],\"feedback\":\"\"}";
    private static final String FAIL = "{\"verdict\":\"FAIL\",\"failed_criteria\":[\"precision\"],\"feedback\":\"try again\"}";
    private static final String RUBRIC = "Check every claim against the evidence.";
    private static final String EVIDENCE = "grounded fact ".repeat(4000);

    private static CompletionResponse text(String value) {
        return CompletionResponse.of(List.of(Choice.of(FinishReason.STOP, Message.of(RoleType.ASSISTANT, value))), new Usage(5, 2, 7));
    }

    private static CompletionResponse lookup() {
        var call = FunctionCall.of("id", "function", "lookup", "{}");
        var message = Message.of(RoleType.ASSISTANT, "tool narration", null, null, List.of(call));
        return CompletionResponse.of(List.of(Choice.of(FinishReason.TOOL_CALLS, message)), new Usage(6, 2, 8));
    }

    private static ToolCall tool() {
        return new ToolCall("lookup", "find evidence", List.of()) {
            @Override
            public ToolCallResult execute(String arguments) {
                return ToolCallResult.completed(EVIDENCE);
            }
        };
    }

    private static Agent agent(MockLLMProvider model, OutcomeRubricGuard guard) {
        return Agent.builder().llmProvider(model).model("main").responseSchema(SCHEMA, true)
            .toolCalls(List.of(tool())).completionGuard(guard).compression(false).build();
    }

    private static OutcomeRubricGuardConfig config(GraderMode mode, List<OutcomeProbe> probes, List<String> paths, List<String> required) {
        return new OutcomeRubricGuardConfig(RUBRIC, probes, SCHEMA, required, mode, null, null, null,
            "judge", 2, OnGraderError.FAIL_CLOSED, paths, new GraderEnvelopeConfig(100, null, null));
    }

    @Test
    void rawEvidenceSurvivesCompressionAndBudgetSpillBeforeARealTieredReview() {
        for (var budgetSpill : List.of(Boolean.TRUE, Boolean.FALSE)) {
            var provider = new Stream();
            provider.addResponses(lookup(), text(FINAL), text(PASS));
            var context = ExecutionContext.builder().sandbox(mock(Sandbox.class)).customVariable("run_nonce", "secret").build();
            var tokens = TokenBudget.of(100_000, 0, null, null, true);
            context.setRunBudget(new RunBudget(null, tokens, null, new TokenEstimator(1), budgetSpill ? 4 : 0));
            context.setDecisionProvider(request -> {
                assertFalse(request.state().contains("secret"));
                assertFalse(request.state().contains("tool narration"));
                assertTrue(request.state().contains("lookup"));
                return DecisionGraderTest.decision("PASS", 0.99);
            });
            var cfg = config(null, List.of(), List.of(), List.of("lookup"));
            var grader = new TieredOutcomeGrader(cfg);
            var captured = new AtomicReference<GradingInput>();
            var guard = new OutcomeRubricGuard(cfg, input -> {
                captured.set(input);
                return grader.grade(input);
            });
            var engine = Agent.builder().llmProvider(provider).model("main").toolCalls(List.of(tool())).responseSchema(SCHEMA, true)
                .completionGuard(guard).compression(new CompressionConfig(Boolean.TRUE, null, null, null, 8000, null)).build();
            assertEquals(FINAL, engine.run("original", context));
            assertTrue(provider.requests.getFirst().responseFormat.jsonSchema.strict);
            assertEquals("original", captured.get().taskInput());
            assertEquals(FINAL, captured.get().candidateOutput());
            assertEquals(EVIDENCE, captured.get().runToolResults().getFirst().rawResult());
            assertFalse(engine.getMessages().stream().anyMatch(m -> EVIDENCE.equals(m.getTextContent())));
            var result = RunHarnessState.of(context).outcomeGuardResult();
            assertTrue(result.evidenceTruncated());
            assertEquals(GuardStatus.SATISFIED, result.status());
            assertEquals(3, provider.getCallCount());
            assertEquals("judge", provider.requests.getLast().model);
            assertTrue(tokens.spentTokens() > 15L);
        }
    }

    @Test
    void independentSchemaGuardRecoversFromAnUnsupportedNativeFormat() {
        var llm = new Stream();
        llm.addError(new IllegalStateException("HTTP 422: response_format unsupported alongside tools"));
        llm.addResponses(text("wrong"), text("```json\n" + FINAL + "\n```"));
        var engine = Agent.builder().toolCalls(List.of(tool())).llmProvider(llm).compression(false).responseSchema(SCHEMA, true).build();
        assertEquals(FINAL, engine.run("query"));
        var state = RunHarnessState.of(engine.getExecutionContext());
        assertTrue(state.nativeResponseFormatDegraded());
        assertTrue(state.outcomeGuardResult().schemaValid());
        assertEquals(1, state.schemaRetryCount());
        assertNull(llm.requests.getLast().responseFormat);
        assertTrue(llm.requests.getLast().messages.getFirst().getJoinedTextContent().contains("required"));
    }

    @Test
    void llmOnlyReceivesNeitherRejectedDraftsNorRuntimeVariablesAndStreamsOneAnswer() {
        var llm = new Stream();
        llm.addResponses(text("malformed"), text(DRAFT), text(FAIL), text(" { \"value\" : 2 } "), text(PASS));
        var engine = agent(llm, new OutcomeRubricGuard(config(GraderMode.LLM_ONLY, null, null, null)));
        var context = ExecutionContext.builder().customVariable("run_nonce", "sensitive").build();
        var stream = new ArrayList<String>();
        engine.setStreamingCallback(stream::add);
        assertEquals(FINAL, engine.run("query", context));
        assertEquals(List.of(FINAL), stream);
        assertNull(context.getDecisionProvider());
        var state = RunHarnessState.of(context);
        assertEquals(1, state.schemaRetryCount());
        assertEquals(2, state.outcomeGuardResult().iterationsUsed());
        assertEquals(GuardStatus.SATISFIED, state.outcomeGuardResult().status());
        var judge = llm.requests.getLast();
        assertEquals(2, judge.messages.size());
        assertTrue(judge.messages.getFirst().getTextContent().contains(RUBRIC));
        var data = judge.messages.getLast().getTextContent();
        assertTrue(data.contains("prior_failed_criteria"));
        assertTrue(data.contains("precision"));
        assertFalse(data.contains("malformed"));
        assertFalse(data.contains("sensitive"));
        assertFalse(data.contains("try again"));
        assertFalse(data.contains(DRAFT));
        assertEquals(FINAL, JsonUtil.fromJson(JsonNode.class, data).get("candidate_output").textValue());
    }

    @Test
    void strongPassSkipsTheJudgeButPathAndUncertaintyRequireReview() {
        var context = ExecutionContext.empty();
        context.setDecisionProvider(request -> DecisionGraderTest.decision("PASS", 0.99));
        var direct = new Stream();
        direct.addResponse(text(FINAL));
        assertEquals(FINAL, agent(direct, new OutcomeRubricGuard(config(null, null, null, null))).run("check", context));
        assertEquals(1, direct.getCallCount());
        for (var probability : List.of(0.99, 0.6)) {
            var model = new Stream();
            model.addResponses(text(FINAL), text(PASS));
            var probe = new OutcomeProbe("quality", OutcomeProbeType.NOUL, "verify", null, null, "false", 0.5, null, null);
            var paths = probability > 0.9 ? List.of("$.value>=2") : List.<String>of();
            context.setDecisionProvider(request -> {
                assertEquals("quality", request.questions().getFirst().name());
                var answer = new DecisionAnswer("quality", DecisionType.NOUL, probability, null, null, null, null, null);
                return new DecisionResponse(Map.of("quality", answer), "quick", new DecisionUsage(3, 1));
            });
            var cfg = config(null, List.of(probe), paths, null);
            assertEquals(FINAL, agent(model, new OutcomeRubricGuard(cfg)).run("check", context));
            assertEquals(2, model.getCallCount());
            assertEquals(probability, RunHarnessState.of(context).outcomeGuardResult().probeScores().get("quality"));
        }
    }

    @Test
    void missingEvidenceExhaustsWithoutAnyGraderCallsAndProviderFailureStopsImmediately() {
        var calls = new AtomicInteger();
        var context = ExecutionContext.empty();
        context.setDecisionProvider(request -> {
            calls.incrementAndGet();
            throw new IllegalStateException("offline");
        });
        var missing = new Stream();
        missing.addResponses(text(DRAFT), text(FINAL));
        var cfg = config(null, null, null, List.of("lookup"));
        var engine = agent(missing, new OutcomeRubricGuard(cfg));
        assertEquals(FINAL, engine.run("task", context));
        assertEquals(0, calls.get());
        assertEquals(GuardStatus.MAX_ITERATIONS_REACHED, RunHarnessState.of(context).outcomeGuardResult().status());
        var failed = new Stream();
        failed.addResponse(text(FINAL));
        var guarded = agent(failed, new OutcomeRubricGuard(config(null, null, null, null)));
        assertNotNull(guarded.getTodoCompletionGuard());
        guarded.run("check", context);
        assertEquals(1, calls.get());
        assertEquals(GuardStatus.GRADER_ERROR, RunHarnessState.of(context).outcomeGuardResult().status());
        RunHarnessState.of(context).setDecideFailClosed(true);
        assertTrue(DecideTool.builder().build().execute("{}", context).isHardFailure());
    }

    private static final class Stream extends MockLLMProvider {
        private final List<CompletionRequest> requests = new ArrayList<>();

        @Override
        protected CompletionResponse doCompletionStream(CompletionRequest request, StreamingCallback callback) {
            requests.add(request);
            var response = doCompletion(request);
            callback.onChunk(response.choices.getFirst().message.content);
            callback.onComplete();
            return response;
        }
    }
}
