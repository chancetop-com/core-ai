package ai.core.agent;

import ai.core.llm.providers.MockLLMProvider;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * A maxTurnNumber of 0 means unlimited (a session role that sets no turn cap); negative values fall
 * back to the same unbounded setting instead of turning the loop off.
 *
 * @author stephen
 */
class AgentMaxTurnUnlimitedTest {
    @Test
    void zeroMaxTurnMeansUnlimited() {
        var agent = Agent.builder().llmProvider(new MockLLMProvider()).maxTurn(0).build();

        assertEquals(Integer.MAX_VALUE, agent.maxTurnNumber);
    }

    @Test
    void missingMaxTurnKeepsTheDefault() {
        var agent = Agent.builder().llmProvider(new MockLLMProvider()).build();

        assertEquals(100, agent.maxTurnNumber);
    }

    @Test
    void positiveMaxTurnIsKept() {
        var agent = Agent.builder().llmProvider(new MockLLMProvider()).maxTurn(7).build();

        assertEquals(7, agent.maxTurnNumber);
    }
}
