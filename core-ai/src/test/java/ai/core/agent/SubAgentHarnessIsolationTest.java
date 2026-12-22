package ai.core.agent;

import ai.core.agent.guard.GuardVerdict;
import ai.core.agent.guard.RunHarnessState;
import ai.core.llm.providers.MockLLMProvider;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * @author Lim Chen
 */
class SubAgentHarnessIsolationTest {
    @Test
    void childRunKeepsItsOwnInputAndCannotReplaceTheParentGuardState() {
        var childModel = new MockLLMProvider();
        childModel.addResponse(AgentStructuredOutputTest.text("child response"));
        var child = Agent.builder().name("child").llmProvider(childModel).compression(false)
            .completionGuard(input -> {
                assertEquals("child query", input.taskInput());
                assertEquals("variable", input.executionContext().getCustomVariable("shared"));
                assertFalse(RunHarnessState.isDecideFailClosed(input.executionContext()));
                return GuardVerdict.satisfied();
            }).build();
        var model = new MockLLMProvider();
        model.addResponses(AgentStructuredOutputTest.toolTurn("child", "{\"query\":\"child query\"}"),
            AgentStructuredOutputTest.text(AgentStructuredOutputTest.FINAL));
        var parent = Agent.builder().llmProvider(model).compression(false)
            .harnessOptions(new AgentHarnessOptions(true, null))
            .responseSchema(AgentStructuredOutputTest.SCHEMA, true).toolCalls(List.of(child.toSubAgentToolCall())).build();
        var context = ExecutionContext.builder().sessionId("session").userId("user").customVariable("shared", "variable").build();
        assertEquals(AgentStructuredOutputTest.FINAL, parent.run("parent query", context));
        var parentState = RunHarnessState.of(context);
        assertEquals("parent query", parentState.evidenceCollector().taskInput());
        assertTrue(RunHarnessState.isDecideFailClosed(context));
        assertTrue(parentState.outcomeGuardResult().schemaValid());
        assertEquals("child response", parentState.evidenceCollector().snapshot().getFirst().rawResult());
        assertNotSame(context, child.getExecutionContext());
        assertEquals("child query", RunHarnessState.of(child.getExecutionContext()).evidenceCollector().taskInput());
    }
}
