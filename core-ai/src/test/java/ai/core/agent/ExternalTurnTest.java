package ai.core.agent;

import ai.core.llm.domain.RoleType;
import ai.core.llm.providers.MockLLMProvider;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ExternalTurnTest {
    /** Its model has no answers prepared, so any call to it fails. */
    private static Agent agent() {
        return Agent.builder().name("external").llmProvider(new MockLLMProvider()).build();
    }

    @Test
    void theRunnerReplacesTheModelLoop() {
        var queries = new ArrayList<String>();
        var agent = agent();
        agent.setTurnRunner((self, query) -> {
            queries.add(query);
            return "answer " + queries.size();
        });

        assertEquals("answer 1", agent.run("/compact now", ExecutionContext.empty()));
        assertEquals("answer 2", agent.run("second", ExecutionContext.empty()));
        agent.injectUserMessage("a scheduled task is due");
        assertEquals("answer 3", agent.continueWithInjectedMessage());

        assertEquals(List.of("/compact now", "second", "a scheduled task is due"), queries);
        assertEquals("answer 3", agent.getOutput());
        assertEquals(List.of(RoleType.USER, RoleType.ASSISTANT, RoleType.USER, RoleType.ASSISTANT, RoleType.USER, RoleType.ASSISTANT),
                agent.getMessages().stream().map(message -> message.role).toList());
    }

    @Test
    void aSilentTurnLeavesNoEmptyAnswer() {
        var agent = agent();
        agent.setTurnRunner((self, query) -> "");
        agent.run("hi", ExecutionContext.empty());
        assertEquals(1, agent.getMessages().size());
    }
}
