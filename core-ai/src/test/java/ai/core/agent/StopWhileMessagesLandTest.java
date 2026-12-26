package ai.core.agent;

import ai.core.agent.AgentPersistence.AgentPersistenceDomain;
import ai.core.llm.domain.FunctionCall;
import ai.core.llm.domain.Message;
import ai.core.llm.domain.RoleType;
import ai.core.llm.providers.MockLLMProvider;
import ai.core.persistence.PersistenceProvider;
import core.framework.json.JSON;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CyclicBarrier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Stop marks and saves the conversation from the thread that asked for it, while the turn thread still adds
 * what the turn produced.
 *
 * @author xander
 */
class StopWhileMessagesLandTest {
    private static List<Message> toolStep(int step) {
        var call = FunctionCall.of("call-" + step, "function", "read_file", "{}");
        return List.of(Message.of(RoleType.ASSISTANT, "step", null, null, List.of(call)),
                Message.of(RoleType.TOOL, "content", "read_file", call.id, null));
    }

    private static void assertResultsFollowTheirCalls(List<Message> messages) {
        for (int i = 0; i < messages.size(); i++) {
            var message = messages.get(i);
            if (message.role != RoleType.ASSISTANT || message.toolCalls == null || message.toolCalls.isEmpty()) continue;
            assertTrue(i + 1 < messages.size(), "a call was saved without its result");
            assertEquals(message.toolCalls.getFirst().id, messages.get(i + 1).toolCallId);
        }
    }

    private static void await(CyclicBarrier barrier) {
        try {
            barrier.await();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    void keepsEveryMessageAndEveryResultNextToItsCall() throws Exception {
        for (int round = 0; round < 500; round++) {
            var store = new LastSave();
            var agent = Agent.builder().llmProvider(new MockLLMProvider()).persistenceProvider(store).build();
            agent.setExecutionContext(ExecutionContext.builder().sessionId("s").persistenceProvider(store).build());
            agent.addMessage(Message.of(RoleType.USER, "do the work"));
            var start = new CyclicBarrier(2);
            var turn = CompletableFuture.runAsync(() -> {
                await(start);
                for (int step = 0; step < 5; step++) agent.addTurnMessages(toolStep(step));
            });

            await(start);
            agent.persistInterruption(CancelReason.USER_CANCELLED);
            var saved = store.messages();
            turn.get();

            assertEquals(12, agent.getMessages().size());
            assertEquals(1, agent.getMessages().stream().filter(AgentInterruptionHandler::isInterruptionMarker).count());
            assertResultsFollowTheirCalls(agent.getMessages());
            assertResultsFollowTheirCalls(saved);
            assertTrue(saved.stream().anyMatch(AgentInterruptionHandler::isInterruptionMarker));
        }
    }

    private static final class LastSave implements PersistenceProvider {
        private volatile String data;

        List<Message> messages() {
            return JSON.fromJSON(AgentPersistenceDomain.class, data).messages;
        }

        @Override
        public void save(String id, String context) {
            data = context;
        }

        @Override
        public void clear() {
            data = null;
        }

        @Override
        public void delete(List<String> ids) {
            data = null;
        }

        @Override
        public Optional<String> load(String id) {
            return Optional.ofNullable(data);
        }
    }
}
