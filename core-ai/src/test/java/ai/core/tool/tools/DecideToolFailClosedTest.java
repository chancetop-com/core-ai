package ai.core.tool.tools;

import ai.core.agent.Agent;
import ai.core.agent.AgentHarnessOptions;
import ai.core.agent.ExecutionContext;
import ai.core.agent.guard.RunHarnessState;
import ai.core.llm.domain.Choice;
import ai.core.llm.domain.CompletionResponse;
import ai.core.llm.domain.FinishReason;
import ai.core.llm.domain.FunctionCall;
import ai.core.llm.domain.Message;
import ai.core.llm.domain.RoleType;
import ai.core.llm.domain.Usage;
import ai.core.llm.providers.MockLLMProvider;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * @author Lim Chen
 */
class DecideToolFailClosedTest {
    private static final String ARGUMENTS = """
        {"state":"value","questions":[{"name":"valid","type":"noul","instructions":"is valid?"}]}
        """;

    @Test
    void optInOnlyAndBothFailureModesAreHardFailures() {
        var tool = DecideTool.builder().build();
        var context = ExecutionContext.empty();
        assertFalse(tool.execute(ARGUMENTS, context).isHardFailure());
        var state = RunHarnessState.attach(context);
        state.setDecideFailClosed(true);
        var missing = tool.execute(ARGUMENTS, context);
        assertTrue(missing.isHardFailure());
        assertTrue(missing.getResult().startsWith("DECIDE_FAIL_CLOSED"));
        context.setDecisionProvider(request -> {
            throw new IllegalStateException("sensitive");
        });
        var failed = tool.execute(ARGUMENTS, context);
        assertTrue(failed.isHardFailure());
        assertFalse(failed.getResult().contains("sensitive"));
        state.setDecideFailClosed(false);
        assertFalse(tool.execute(ARGUMENTS, context).isHardFailure());
    }

    @Test
    void aHardDecisionFailureStopsTheAgentBeforeAnotherTurn() {
        var llm = new MockLLMProvider();
        var call = FunctionCall.of("id", "function", "decide", ARGUMENTS);
        var message = Message.of(RoleType.ASSISTANT, "calling", null, null, List.of(call));
        llm.addResponse(CompletionResponse.of(List.of(Choice.of(FinishReason.TOOL_CALLS, message)), new Usage(4, 1, 5)));
        var agent = Agent.builder().llmProvider(llm).toolCalls(List.of(DecideTool.builder().build())).compression(false)
            .harnessOptions(new AgentHarnessOptions(true, null)).build();
        var error = assertThrows(RuntimeException.class, () -> agent.run("evaluate"));
        assertTrue(error.getMessage().contains("DECIDE_FAIL_CLOSED"));
        assertEquals(1, llm.getCallCount());
    }
}
