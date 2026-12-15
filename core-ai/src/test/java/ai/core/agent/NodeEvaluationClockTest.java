package ai.core.agent;

import ai.core.llm.domain.Choice;
import ai.core.llm.domain.CompletionResponse;
import ai.core.llm.domain.FinishReason;
import ai.core.llm.domain.Message;
import ai.core.llm.domain.RoleType;
import ai.core.llm.domain.Usage;
import ai.core.llm.providers.MockLLMProvider;
import ai.core.prompt.SystemVariables;
import org.junit.jupiter.api.Test;

import java.time.ZonedDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * @author stephen
 */
class NodeEvaluationClockTest {
    @Test
    void evaluationClockOverridesSystemCurrentTimeVariable() {
        var provider = new MockLLMProvider();
        provider.addResponse(CompletionResponse.of(
            List.of(Choice.of(FinishReason.STOP, Message.of(RoleType.ASSISTANT, "done"))),
            new Usage(5, 1, 6)));
        var agent = Agent.builder()
            .name("clock-test")
            .description("clock test agent")
            .systemPrompt("Current time={{system.time}}")
            .llmProvider(provider)
            .build();

        var frozenClock = "2026-06-01T08:30:00Z";
        var context = ExecutionContext.builder()
            .customVariable(SystemVariables.EVALUATION_CLOCK_KEY, frozenClock)
            .build();
        agent.run("hello", context);

        var expectedTime = ZonedDateTime.parse(frozenClock).toString();
        var systemText = agent.getMessages().getFirst().getTextContent();
        assertTrue(systemText.contains(expectedTime), systemText);
    }
}
