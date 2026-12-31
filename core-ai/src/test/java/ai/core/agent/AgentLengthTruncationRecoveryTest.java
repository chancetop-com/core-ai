package ai.core.agent;

import ai.core.agent.guard.GuardVerdict;
import ai.core.agent.lifecycle.AbstractLifecycle;
import ai.core.agent.lifecycle.ResponseValidationLifecycle;
import ai.core.llm.domain.Choice;
import ai.core.llm.domain.CompletionRequest;
import ai.core.llm.domain.CompletionResponse;
import ai.core.llm.domain.FinishReason;
import ai.core.llm.domain.FunctionCall;
import ai.core.llm.domain.Message;
import ai.core.llm.domain.RoleType;
import ai.core.llm.domain.Usage;
import ai.core.llm.providers.MockLLMProvider;
import ai.core.prompt.Prompts;
import ai.core.tool.ToolCall;
import ai.core.tool.ToolCallResult;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * @author stephen
 */
class AgentLengthTruncationRecoveryTest {
    private static CompletionResponse textResponse(FinishReason finishReason, String content) {
        return CompletionResponse.of(
                List.of(Choice.of(finishReason, Message.of(RoleType.ASSISTANT, content))),
                new Usage(5, 5, 10));
    }

    private static CompletionResponse toolCallResponse(FinishReason finishReason, FunctionCall... calls) {
        var message = Message.of(RoleType.ASSISTANT, "", null, null, List.of(calls));
        return CompletionResponse.of(List.of(Choice.of(finishReason, message)), new Usage(5, 5, 10));
    }

    private static ToolCall countingTool(String name, AtomicInteger executions, String result) {
        return new ToolCall(name, "Test tool", List.of()) {
            @Override
            public ToolCallResult execute(String arguments) {
                executions.incrementAndGet();
                return ToolCallResult.completed(result);
            }
        };
    }

    @Test
    void continuesTruncatedTextReplyAndStitchesOutput() {
        var provider = new MockLLMProvider();
        provider.addResponses(
                textResponse(FinishReason.LENGTH, "Hello, "),
                textResponse(FinishReason.LENGTH, "wor"),
                textResponse(FinishReason.STOP, "ld!"));
        var agent = Agent.builder()
                .name("length-text")
                .systemPrompt("test")
                .llmProvider(provider)
                .compression(false)
                .build();

        var output = agent.run("say hello");

        assertEquals("Hello, world!", output);
        assertEquals(3, provider.getCallCount());
        long reminders = agent.getMessages().stream()
                .filter(m -> m.role == RoleType.USER && Prompts.LENGTH_CONTINUATION_REMINDER.equals(m.getTextContent()))
                .count();
        assertEquals(2, reminders);
    }

    @Test
    void capsConsecutiveTextLengthContinuationsAndStopsCleanly() {
        var provider = new MockLLMProvider();
        provider.addResponses(
                textResponse(FinishReason.LENGTH, "p1-"),
                textResponse(FinishReason.LENGTH, "p2-"),
                textResponse(FinishReason.LENGTH, "p3-"),
                textResponse(FinishReason.LENGTH, "p4"),
                textResponse(FinishReason.STOP, "should-not-run"));
        var agent = Agent.builder()
                .name("length-cap")
                .systemPrompt("test")
                .llmProvider(provider)
                .maxTurn(10)
                .compression(false)
                .build();

        var output = agent.run("write long text");

        assertEquals("p1-p2-p3-p4", output);
        assertEquals(Agent.MAX_LENGTH_CONTINUATIONS + 1, provider.getCallCount());
        assertEquals(RoleType.ASSISTANT, agent.getMessages().getLast().role);
        assertEquals("p4", agent.getMessages().getLast().getTextContent());
    }

    @Test
    void resetsContinuationStreakAfterNormalTurn() {
        var executions = new AtomicInteger();
        var provider = new MockLLMProvider();
        provider.addResponses(
                textResponse(FinishReason.LENGTH, "chunk1"),
                textResponse(FinishReason.LENGTH, "chunk2"),
                toolCallResponse(FinishReason.TOOL_CALLS, FunctionCall.of("call_ok", "function", "ping", "{}")),
                textResponse(FinishReason.LENGTH, "after1-"),
                textResponse(FinishReason.LENGTH, "after2-"),
                textResponse(FinishReason.LENGTH, "after3-"),
                textResponse(FinishReason.STOP, "done"));
        var agent = Agent.builder()
                .name("length-reset")
                .systemPrompt("test")
                .llmProvider(provider)
                .toolCalls(List.of(countingTool("ping", executions, "pong")))
                .maxTurn(12)
                .compression(false)
                .build();

        var output = agent.run("run");

        assertEquals(1, executions.get());
        assertEquals(7, provider.getCallCount());
        assertTrue(output.endsWith("after1-after2-after3-done"), output);
    }

    @Test
    void skipsCompletionGuardsOnIncompleteTurnsAndStitchesGuardedCandidate() {
        var provider = new MockLLMProvider();
        provider.addResponses(
                textResponse(FinishReason.LENGTH, "{\"value\":"),
                textResponse(FinishReason.STOP, "2}"));
        var evaluatedCandidates = new ArrayList<String>();
        var agent = Agent.builder()
                .name("length-guarded")
                .systemPrompt("test")
                .llmProvider(provider)
                .responseSchema(AgentStructuredOutputTest.SCHEMA, true)
                .completionGuard(input -> {
                    evaluatedCandidates.add(input.candidateOutput());
                    return GuardVerdict.satisfied();
                })
                .compression(false)
                .build();

        var output = agent.run("return json");

        assertEquals(AgentStructuredOutputTest.FINAL, output);
        assertEquals(2, provider.getCallCount());
        assertEquals(List.of(AgentStructuredOutputTest.FINAL), evaluatedCandidates);
    }

    @Test
    void responseValidationLifecycleDoesNotInterceptLengthTruncatedBlankReply() {
        var provider = new MockLLMProvider();
        provider.addResponses(
                textResponse(FinishReason.LENGTH, ""),
                textResponse(FinishReason.STOP, "actual answer"));
        var agent = Agent.builder()
                .name("length-blank")
                .systemPrompt("test")
                .llmProvider(provider)
                .addAgentLifecycle(new ResponseValidationLifecycle())
                .compression(false)
                .build();

        var output = agent.run("think and answer");

        assertEquals("actual answer", output);
        assertEquals(2, provider.getCallCount());
        boolean hasEmptyReminder = agent.getMessages().stream()
                .anyMatch(m -> Prompts.EMPTY_RESPONSE_REMINDER.equals(m.getTextContent()));
        assertFalse(hasEmptyReminder);
    }

    @Test
    void truncatedToolCallsAreNeverExecutedAndEmitMatchingToolErrorMessages() {
        var executions = new AtomicInteger();
        var provider = new MockLLMProvider();
        provider.addResponses(
                toolCallResponse(
                        FinishReason.LENGTH,
                        FunctionCall.of("call_trunc_1", "function", "write_file", "{\"path\":\"a.txt\",\"content\":\"cut"),
                        FunctionCall.of("call_trunc_2", "function", "write_file", "{\"path\":\"b.txt\",\"content\":\"also")),
                toolCallResponse(
                        FinishReason.TOOL_CALLS,
                        FunctionCall.of("call_ok_1", "function", "write_file", "{\"path\":\"a.txt\",\"content\":\"ok\"}")),
                textResponse(FinishReason.STOP, "file written"));
        var capturedToolNames = new ArrayList<String>();
        var agent = Agent.builder()
                .name("length-tool")
                .systemPrompt("test")
                .llmProvider(provider)
                .toolCalls(List.of(countingTool("write_file", executions, "saved")))
                .addAgentLifecycle(new AbstractLifecycle() {
                    @Override
                    public void beforeModel(CompletionRequest request, ExecutionContext context) {
                        if (capturedToolNames.isEmpty()) {
                            request.messages.stream()
                                    .filter(m -> m.role == RoleType.TOOL)
                                    .map(m -> m.name)
                                    .forEach(capturedToolNames::add);
                        }
                    }
                })
                .compression(false)
                .build();

        var output = agent.run("write file");

        assertEquals("file written", output);
        assertEquals(1, executions.get(), "truncated tool calls must never be executed");
        assertEquals(3, provider.getCallCount());
        assertEquals(List.of("write_file", "write_file"), capturedToolNames);

        var toolMessages = agent.getMessages().stream()
                .filter(m -> m.role == RoleType.TOOL)
                .toList();
        assertEquals(3, toolMessages.size());
        assertEquals("call_trunc_1", toolMessages.get(0).toolCallId);
        assertEquals(Prompts.LENGTH_TRUNCATED_TOOL_CALL_ERROR, toolMessages.get(0).getTextContent());
        assertEquals("call_trunc_2", toolMessages.get(1).toolCallId);
        assertEquals(Prompts.LENGTH_TRUNCATED_TOOL_CALL_ERROR, toolMessages.get(1).getTextContent());
        assertEquals("call_ok_1", toolMessages.get(2).toolCallId);
        assertEquals("saved", toolMessages.get(2).getTextContent());
    }

    @Test
    void capsTruncatedToolCallRetriesWhileKeepingHistoryProtocolValid() {
        var executions = new AtomicInteger();
        var provider = new MockLLMProvider();
        for (int i = 1; i <= 5; i++) {
            provider.addResponse(toolCallResponse(
                    FinishReason.LENGTH,
                    FunctionCall.of("call_trunc_" + i, "function", "write_file", "{\"partial\":" + i)));
        }
        var agent = Agent.builder()
                .name("length-tool-cap")
                .systemPrompt("test")
                .llmProvider(provider)
                .toolCalls(List.of(countingTool("write_file", executions, "saved")))
                .maxTurn(10)
                .compression(false)
                .build();

        agent.run("write huge file");

        assertEquals(0, executions.get());
        assertEquals(Agent.MAX_LENGTH_CONTINUATIONS + 1, provider.getCallCount());
        var messages = agent.getMessages();
        assertEquals(RoleType.TOOL, messages.getLast().role);
        for (int i = 0; i < messages.size(); i++) {
            var message = messages.get(i);
            if (message.role == RoleType.ASSISTANT && message.toolCalls != null && !message.toolCalls.isEmpty()) {
                for (int j = 0; j < message.toolCalls.size(); j++) {
                    var toolReply = messages.get(i + 1 + j);
                    assertEquals(RoleType.TOOL, toolReply.role);
                    assertEquals(message.toolCalls.get(j).id, toolReply.toolCallId);
                }
            }
        }
    }

    @Test
    void doesNotContinueTruncatedTextReplyWhenCancelled() {
        var provider = new MockLLMProvider();
        provider.addResponses(
                textResponse(FinishReason.LENGTH, "partial before cancel"),
                textResponse(FinishReason.STOP, "should-not-be-called"));
        var agent = Agent.builder()
                .name("length-cancel")
                .systemPrompt("test")
                .llmProvider(provider)
                .addAgentLifecycle(new AbstractLifecycle() {
                    @Override
                    public void afterModel(CompletionRequest request, CompletionResponse response, ExecutionContext context) {
                        context.getCancellationToken().cancel(CancelReason.USER_CANCELLED);
                    }
                })
                .compression(false)
                .build();

        var output = agent.run("start");

        assertEquals("partial before cancel", output);
        assertEquals(1, provider.getCallCount());
        assertEquals(RoleType.ASSISTANT, agent.getMessages().getLast().role);
    }
}
