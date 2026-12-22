package ai.core.agent;

import ai.core.agent.guard.GuardStatus;
import ai.core.agent.guard.GuardVerdict;
import ai.core.agent.guard.JsonSchemaCompletionGuard;
import ai.core.agent.guard.RunHarnessState;
import ai.core.api.server.session.AgentEventListener;
import ai.core.api.server.session.LlmFirstTokenEvent;
import ai.core.api.server.session.TextChunkEvent;
import ai.core.api.server.session.TurnCompleteEvent;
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
import ai.core.session.InMemoryToolPermissionStore;
import ai.core.session.InProcessAgentSession;
import ai.core.tool.ToolCall;
import ai.core.tool.ToolCallResult;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * @author Lim Chen
 */
class AgentStructuredOutputTest {
    static final String SCHEMA = """
        {"type":"object","properties":{"value":{"type":"integer"}},"required":["value"],"additionalProperties":false}
        """;
    static final String FINAL = "{\"value\":2}";

    static CompletionResponse text(String content) {
        return CompletionResponse.of(List.of(Choice.of(FinishReason.STOP, Message.of(RoleType.ASSISTANT, content))), new Usage(3, 2, 5));
    }

    static CompletionResponse toolTurn(String name, String args) {
        var call = FunctionCall.of("call", "function", name, args);
        var msg = Message.of(RoleType.ASSISTANT, "commentary", null, null, List.of(call));
        return CompletionResponse.of(List.of(Choice.of(FinishReason.TOOL_CALLS, msg)), new Usage(3, 2, 5));
    }

    static ToolCall lookup() {
        return new ToolCall("lookup", "Find a value", List.of()) {
            @Override
            public ToolCallResult execute(String arguments) {
                return ToolCallResult.completed("raw value");
            }
        };
    }

    @Test
    void isolatesToolCommentaryAndDraftsRetainingHistoryAndOriginalInput() {
        var provider = new MockLLMProvider();
        provider.addResponses(toolTurn("lookup", "{}"), text("bad draft"), text("{ \"value\" : 1 }"), text(" { \"value\" : 2 } "));
        var seen = new ArrayList<String>();
        var agent = Agent.builder().llmProvider(provider).compression(false).toolCalls(List.of(lookup()))
            .promptTemplate("prefix {{key}} ").responseSchema(SCHEMA, true)
            .completionGuard(input -> {
                assertEquals("original query", input.taskInput());
                assertEquals(1, input.runToolResults().size());
                assertEquals("raw value", input.runToolResults().getFirst().rawResult());
                assertEquals(1, input.runToolResults().getFirst().turnIndex());
                seen.add(input.candidateOutput());
                if (input.iterationIndex() == 1) return new GuardVerdict(GuardStatus.NEEDS_REVISION, "check the value", Map.of());
                return GuardVerdict.satisfied();
            }).build();
        var context = ExecutionContext.builder().customVariable("key", "sensitive").build();
        assertEquals(FINAL, agent.run("original query", context));
        assertEquals(FINAL, agent.getOutput());
        assertEquals(List.of("{\"value\":1}", FINAL), seen);
        assertInstanceOf(JsonSchemaCompletionGuard.class, agent.getCompletionGuards().getFirst());
        assertThrows(UnsupportedOperationException.class, () -> agent.getCompletionGuards().clear());
        var history = agent.getMessages().stream().map(Message::getTextContent).toList();
        assertTrue(history.contains("commentary"));
        assertTrue(history.contains("bad draft"));
        assertTrue(history.contains("check the value"));
        assertTrue(RunHarnessState.of(context).outcomeGuardResult().schemaValid());
    }

    @Test
    void legacyTextPreservesParagraphsAndTheNextRunOwnsFreshState() {
        var llm = new MockLLMProvider();
        llm.addResponses(toolTurn("lookup", "{}"), text("done"), text("next"));
        var agent = Agent.builder().toolCalls(List.of(lookup())).llmProvider(llm).compression(false).build();
        var context = ExecutionContext.empty();
        assertEquals("commentary\n\ndone", agent.run("one", context));
        var initial = RunHarnessState.of(context);
        assertEquals("next", agent.run("two", context));
        assertNotSame(initial, RunHarnessState.of(context));
        assertEquals("two", RunHarnessState.of(context).evidenceCollector().taskInput());
    }

    @Test
    void sessionPublishesOnlyAcceptedNormalizedTextAndKeepsFirstTokenEvents() throws InterruptedException {
        var llm = new StreamingProvider();
        llm.addResponses(text("private draft"), text(" { \"value\" : 2 } "));
        var agent = Agent.builder().llmProvider(llm).responseSchema(SCHEMA, true).compression(false).build();
        var session = new InProcessAgentSession("guarded", agent, true, new InMemoryToolPermissionStore());
        var done = new CountDownLatch(1);
        var chunks = new CopyOnWriteArrayList<String>();
        var firstTokens = new AtomicInteger();
        try {
            session.onEvent(new AgentEventListener() {
                @Override
                public void onTextChunk(TextChunkEvent event) {
                    chunks.add(event.chunk);
                }
                @Override
                public void onLlmFirstToken(LlmFirstTokenEvent event) {
                    firstTokens.incrementAndGet();
                }
                @Override
                public void onTurnComplete(TurnCompleteEvent event) {
                    done.countDown();
                }
            });
            session.sendMessage("task");
            assertTrue(done.await(10, TimeUnit.SECONDS));
            assertEquals(List.of(FINAL), chunks);
            assertTrue(firstTokens.get() > 0);
        } finally {
            session.close();
        }
    }

    @Test
    void invalidSchemaExhaustionDoesNotPublishRejectedOutputOrRetryForever() {
        var llm = new StreamingProvider();
        llm.addResponses(text("draft 1"), text("draft 2"), text("draft 3"));
        var chunks = new ArrayList<String>();
        var agent = Agent.builder().llmProvider(llm).responseSchema(SCHEMA, false).compression(false).maxTurn(3).build();
        agent.setStreamingCallback(chunks::add);
        assertEquals("", agent.run("test"));
        var state = RunHarnessState.of(agent.getExecutionContext());
        assertEquals(GuardStatus.MAX_ITERATIONS_REACHED, state.outcomeGuardResult().status());
        assertFalse(state.outcomeGuardResult().schemaValid());
        assertEquals(2, state.schemaRetryCount());
        assertTrue(chunks.isEmpty());
    }

    @Test
    void terminalGuardVerdictsStopBeforeNextModelCall() {
        for (var status : List.of(GuardStatus.GRADER_ERROR, GuardStatus.MAX_ITERATIONS_REACHED)) {
            var llm = new StreamingProvider();
            llm.addResponse(text(FINAL));
            var agent = Agent.builder().llmProvider(llm).compression(false)
                .completionGuard(context -> new GuardVerdict(status, null, null)).build();
            var chunks = new ArrayList<String>();
            agent.setStreamingCallback(chunks::add);
            assertEquals(FINAL, agent.run("query"));
            assertEquals(1, llm.getCallCount());
            assertTrue(chunks.isEmpty());
        }
    }

    @Test
    void contextSkipsNullsAndChildrenDoNotShareHarnessState() {
        var variables = new HashMap<String, Object>();
        variables.put(null, "value");
        variables.put("missing", null);
        variables.put("other", "ok");
        var parent = ExecutionContext.builder().customVariables(variables).build();
        assertEquals(Map.of("other", "ok"), parent.getCustomVariables());
        var parentState = RunHarnessState.attach(parent);
        var child = ExecutionContext.builder().customVariables(parent.getCustomVariables()).build();
        var provider = new MockLLMProvider();
        provider.addResponse(text(FINAL));
        var agent = Agent.builder().llmProvider(provider).compression(false).responseSchema(SCHEMA, true).build();
        agent.run("query", child);
        assertNotSame(parentState, RunHarnessState.of(child));
    }

    private static final class StreamingProvider extends MockLLMProvider {
        @Override
        protected CompletionResponse doCompletionStream(CompletionRequest request, StreamingCallback callback) {
            var response = doCompletion(request);
            callback.onChunk(response.choices.getFirst().message.content);
            callback.onComplete();
            return response;
        }
    }
}
