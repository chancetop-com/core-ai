package ai.core.agent;

import ai.core.llm.domain.FunctionCall;
import ai.core.llm.domain.Message;
import ai.core.llm.domain.RoleType;
import ai.core.llm.providers.MockLLMProvider;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * @author xander
 */
class MessageNormalizerTest {
    private static Message calls(String... ids) {
        return Message.of(RoleType.ASSISTANT, "", null, null,
                List.of(ids).stream().map(id -> FunctionCall.of(id, "function", "deploy", "{}")).toList());
    }

    private static Message result(String id) {
        return Message.of(RoleType.TOOL, "done", "deploy", id, null);
    }

    private static List<String> shape(Agent agent) {
        return agent.getMessages().stream().map(message -> message.role == RoleType.TOOL ? "TOOL " + message.toolCallId : message.role.name()).toList();
    }

    private final Agent agent = Agent.builder().llmProvider(new MockLLMProvider()).build();

    @Test
    void answersAnOpenCallBeforeTheMarkerOfTheStopThatLeftItOpen() {
        agent.addMessages(List.of(Message.of(RoleType.USER, "ship it"), calls("a", "b"), result("a")));
        agent.persistInterruption(CancelReason.USER_CANCELLED);

        MessageNormalizer.normalize(agent);

        assertEquals(List.of("USER", "ASSISTANT", "TOOL a", "TOOL b", "USER"), shape(agent));
    }

    @Test
    void leavesAnAnsweredConversationAlone() {
        agent.addMessages(List.of(Message.of(RoleType.USER, "ship it"), calls("a"), result("a"), Message.of(RoleType.ASSISTANT, "shipped")));
        var before = List.copyOf(agent.getMessages());

        MessageNormalizer.normalize(agent);

        assertEquals(before, List.copyOf(agent.getMessages()));
    }
}
