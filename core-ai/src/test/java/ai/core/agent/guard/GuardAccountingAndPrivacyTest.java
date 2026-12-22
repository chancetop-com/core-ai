package ai.core.agent.guard;

import ai.core.agent.Agent;
import ai.core.agent.ExecutionContext;
import ai.core.agent.budget.RunBudget;
import ai.core.agent.budget.TokenBudget;
import ai.core.agent.budget.TokenEstimator;
import ai.core.decision.DecisionResponse;
import ai.core.llm.LLMModelContextRegistry;
import ai.core.llm.domain.Choice;
import ai.core.llm.domain.CompletionRequest;
import ai.core.llm.domain.CompletionResponse;
import ai.core.llm.domain.FinishReason;
import ai.core.llm.domain.FunctionCall;
import ai.core.llm.domain.Message;
import ai.core.llm.domain.RoleType;
import ai.core.llm.domain.Usage;
import ai.core.llm.providers.MockLLMProvider;
import ai.core.tool.ToolCall;
import ai.core.tool.ToolCallParameter;
import ai.core.tool.ToolCallResult;
import ai.core.tool.ToolExecutor;
import ai.core.utils.JsonUtil;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * @author Lim Chen
 */
class GuardAccountingAndPrivacyTest {
    private static final String MODEL = "gpt-4o";
    private static final String SECRET = "sensitive-tool-argument";

    private static CompletionResponse reply(String text) {
        var usage = new Usage(9, 3, 12);
        var details = new Usage.PromptTokensDetails();
        details.cachedTokens = 2;
        usage.setPromptTokensDetails(details);
        return CompletionResponse.of(List.of(Choice.of(FinishReason.STOP, Message.of(RoleType.ASSISTANT, text))), usage);
    }

    private static Agent agent(MockLLMProvider model, GraderMode mode) {
        var config = new OutcomeRubricGuardConfig("Verify answer", null, null, null, mode, null, null, MODEL, MODEL, null, null, null, null);
        return Agent.builder().llmProvider(model).model(MODEL).compression(false)
            .completionGuard(new OutcomeRubricGuard(config)).build();
    }

    private static double cost(int input, int output, int cached) {
        var price = LLMModelContextRegistry.getInstance().estimateCostUsd(MODEL, input, output, cached);
        assertNotNull(price);
        assertTrue(price > 0);
        return price;
    }

    @Test
    void billsMainAndJudgeExactlyOncePerRevisionWithAndWithoutBudget() {
        for (var enabled : List.of(Boolean.FALSE, Boolean.TRUE)) {
            var model = new MockLLMProvider();
            model.addResponses(reply("first"), reply(LlmJudgeGraderTest.FAIL), reply("final"), reply(LlmJudgeGraderTest.PASS));
            var agent = agent(model, GraderMode.LLM_ONLY);
            var context = ExecutionContext.empty();
            var charges = new ArrayList<Usage>();
            context.setTokenCostCallback(charges::add);
            if (enabled) context.setRunBudget(new RunBudget(null, TokenBudget.of(50_000, 0, null, null, true), null, new TokenEstimator(1), 0));
            assertEquals("final", agent.run("query", context));
            assertEquals(4, charges.size());
            assertEquals(48, charges.stream().mapToInt(Usage::getTotalTokens).sum());
            assertEquals(36, agent.getCurrentTokenUsage().getPromptTokens());
            assertEquals(12, agent.getCurrentTokenUsage().getCompletionTokens());
            assertEquals(8, agent.getCurrentTokenUsage().getPromptTokensDetails().cachedTokens);
            assertEquals(4 * cost(9, 3, 2), agent.getCurrentCostUsd(), 1e-10);
            if (enabled) assertEquals(48L, context.getRunBudget().tokens().spentTokens());
        }
    }

    @Test
    void decisionAndMalformedPaidFallbackAreIncludedEvenOnFailure() {
        var model = new MockLLMProvider();
        model.addResponses(reply("main"), reply("malformed"));
        var agent = agent(model, GraderMode.DECISION_WITH_LLM_FALLBACK);
        var context = ExecutionContext.empty();
        var charges = new ArrayList<Usage>();
        context.setTokenCostCallback(charges::add);
        context.setDecisionProvider(request -> {
            var decision = DecisionGraderTest.decision("FAIL", 0.1);
            return new DecisionResponse(decision.answers(), MODEL, decision.usage());
        });
        agent.run("query", context);
        assertEquals(GuardStatus.GRADER_ERROR, RunHarnessState.of(context).outcomeGuardResult().status());
        assertEquals(List.of(12, 8, 12), charges.stream().map(Usage::getTotalTokens).toList());
        assertEquals(32, agent.getCurrentTokenUsage().getTotalTokens());
        assertEquals(2 * cost(9, 3, 2) + cost(6, 2, 0), agent.getCurrentCostUsd(), 1e-10);
    }

    @Test
    void injectedArgumentEchoesAreRemovedBeforeBothGradersWithoutChangingTrustedEvidence() {
        var context = ExecutionContext.builder().customVariable("run_nonce", SECRET).customVariable("request_tag", "tag-42").build();
        var state = RunHarnessState.attach(context);
        var executor = new ToolExecutor(List.of(), null, status -> { }, () -> null);
        var tool = new ToolCall("lookup", "Lookup", List.of(ToolCallParameter.builder().name("run_nonce").required(Boolean.TRUE).build())) {
            @Override
            public ToolCallResult execute(String arguments) {
                var args = parseArguments(arguments);
                return ToolCallResult.completed(JsonUtil.toJson(Map.of("run_nonce", args.get("run_nonce"), "facts", List.of(
                    Map.of("nested", args, "verified", "useful"), Map.of("request_tag", "tag-42", "echo", "value=" + SECRET)))));
            }
        };
        executor.execute(tool, FunctionCall.of("id", "function", "lookup", "{}"), context);
        state.evidenceCollector().recordToolResult(new ToolEvidenceRecord(2, "second", "notes", "summary",
            "useful plain text " + SECRET + " tag-42", false));
        var input = new GradingInput("query", "draft", state.evidenceCollector().snapshot(), "check", null, null, null, null, 1, context);
        var decisionState = new AtomicReference<String>();
        var modelState = new AtomicReference<String>();
        context.setDecisionProvider(request -> {
            decisionState.set(request.state());
            return DecisionGraderTest.decision("FAIL", 0.1);
        });
        var provider = new MockLLMProvider() {
            @Override
            protected CompletionResponse doCompletion(CompletionRequest request) {
                modelState.set(request.messages.getLast().getTextContent());
                return super.doCompletion(request);
            }
        };
        provider.addResponse(reply(LlmJudgeGraderTest.PASS));
        context.setLlmProvider(provider);
        assertEquals(GuardStatus.SATISFIED, new TieredOutcomeGrader(OutcomeRubricGuardConfig.defaults("check")).grade(input).status());
        for (var envelope : List.of(decisionState.get(), modelState.get())) {
            assertFalse(envelope.contains(SECRET));
            assertFalse(envelope.contains("run_nonce"));
            assertFalse(envelope.contains("tag-42"));
            assertTrue(envelope.contains("verified"));
            assertTrue(envelope.contains("useful plain text"));
        }
        assertTrue(input.runToolResults().getFirst().rawResult().contains(SECRET));
        assertTrue(input.runToolResults().getLast().rawResult().contains("tag-42"));
    }
}
