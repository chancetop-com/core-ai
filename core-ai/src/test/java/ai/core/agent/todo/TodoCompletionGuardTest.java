package ai.core.agent.todo;

import ai.core.agent.Agent;
import ai.core.agent.ExecutionContext;
import ai.core.agent.lifecycle.PlanUpdateLifecycle;
import ai.core.api.server.session.PlanUpdateEvent;
import ai.core.decision.DecisionAnswer;
import ai.core.decision.DecisionException;
import ai.core.decision.DecisionOptions;
import ai.core.decision.DecisionProvider;
import ai.core.decision.DecisionRequest;
import ai.core.decision.DecisionResponse;
import ai.core.decision.DecisionType;
import ai.core.decision.DecisionUsage;
import ai.core.llm.domain.Choice;
import ai.core.llm.domain.CompletionResponse;
import ai.core.llm.domain.FinishReason;
import ai.core.llm.domain.FunctionCall;
import ai.core.llm.domain.Message;
import ai.core.llm.domain.RoleType;
import ai.core.llm.domain.Usage;
import ai.core.llm.providers.MockLLMProvider;
import ai.core.persistence.PersistenceProvider;
import ai.core.session.transcript.TranscriptProjection;
import ai.core.telemetry.AgentTracer;
import ai.core.telemetry.RecordingSpanProcessor;
import ai.core.tool.ToolCallAsyncTask;
import ai.core.tool.ToolCallAsyncTaskManager;
import ai.core.tool.ToolCallResult;
import ai.core.tool.tools.TodoStore;
import ai.core.tool.tools.WriteTodoTaskTool;
import ai.core.tool.tools.WriteTodosTool;
import ai.core.utils.JsonUtil;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.sdk.OpenTelemetrySdk;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * @author stephen
 */
class TodoCompletionGuardTest {
    private static final AttributeKey<String> ATTR_OUTCOME = AttributeKey.stringKey("todo.guard.outcome");

    private static CompletionResponse toolCallResponse(String callId, String toolName, String argsJson, String content) {
        var call = FunctionCall.of(callId, "function", toolName, argsJson);
        var msg = Message.of(RoleType.ASSISTANT, content, null, null, List.of(call));
        return CompletionResponse.of(List.of(Choice.of(FinishReason.TOOL_CALLS, msg)), new Usage(20, 10, 30));
    }

    private static CompletionResponse textResponse(String text) {
        return CompletionResponse.of(
                List.of(Choice.of(FinishReason.STOP, Message.of(RoleType.ASSISTANT, text))),
                new Usage(20, 15, 35));
    }

    private static DecisionResponse choiceResponse(String choice, Map<String, Double> probabilities) {
        var answer = new DecisionAnswer(TodoCompletionPrompts.QUESTION_NAME, DecisionType.CHOICE,
                probabilities.get(choice), choice, null, probabilities, 0.9, null);
        return new DecisionResponse(Map.of(TodoCompletionPrompts.QUESTION_NAME, answer),
                "microsoft-decision-1", new DecisionUsage(120, 1));
    }

    @AfterEach
    void resetGlobalConfig() {
        System.clearProperty(TodoCompletionGuardConfig.SYS_PROP_ENABLED);
        TodoCompletionGuardConfig.configureRuntimeEnabled(null);
    }

    @Test
    void nudgesAgentWhenItForgotToUpdateTodosAndCompletesWithinSameTurn() {
        var spans = new RecordingSpanProcessor();
        var tracerProvider = SdkTracerProvider.builder().addSpanProcessor(spans).build();
        try {
            var openTelemetry = OpenTelemetrySdk.builder().setTracerProvider(tracerProvider).build();
            var llm = new MockLLMProvider();
            llm.addResponse(toolCallResponse("c1", WriteTodosTool.WT_TOOL_NAME,
                    "{\"todos\":[{\"content\":\"Implement fix\",\"status\":\"COMPLETED\"},"
                            + "{\"content\":\"Run unit tests\",\"status\":\"IN_PROGRESS\"}]}",
                    "Starting plan."));
            llm.addResponse(textResponse("I implemented the fix and all unit tests passed."));
            llm.addResponse(toolCallResponse("c2", WriteTodosTool.WT_TOOL_NAME,
                    "{\"todos\":[{\"content\":\"Implement fix\",\"status\":\"COMPLETED\"},"
                            + "{\"content\":\"Run unit tests\",\"status\":\"COMPLETED\"}]}",
                    ""));
            llm.addResponse(textResponse("Updated the todo list—everything is complete."));

            var planEvents = new ArrayList<PlanUpdateEvent>();
            var capturedState = new AtomicReference<String>();
            var decisionCalls = new AtomicInteger();
            DecisionProvider decision = request -> {
                decisionCalls.incrementAndGet();
                capturedState.set(request.state());
                return choiceResponse(TodoCompletionPrompts.LABEL_FORGOT, Map.of(
                        TodoCompletionPrompts.LABEL_FORGOT, 0.88,
                        TodoCompletionPrompts.LABEL_PREMATURE, 0.05,
                        TodoCompletionPrompts.LABEL_WAITING, 0.05,
                        TodoCompletionPrompts.LABEL_DEFERRED, 0.02));
            };

            var agent = Agent.builder()
                    .name("coder")
                    .llmProvider(llm)
                    .toolCalls(List.of(WriteTodosTool.self()))
                    .addAgentLifecycle(new PlanUpdateLifecycle(planEvents::add))
                    .tracer(new AgentTracer(openTelemetry, true))
                    .build();
            var context = ExecutionContext.builder().sessionId("s-forgot").build();
            context.setDecisionProvider(decision);

            var output = agent.run("Fix the bug and run tests", context);

            assertEquals(1, decisionCalls.get());
            assertEquals(2, planEvents.size());
            assertEquals("COMPLETED", planEvents.getLast().todos.get(1).status);
            assertTrue(output.contains("I implemented the fix and all unit tests passed."));
            assertTrue(output.contains("Updated the todo list—everything is complete."));
            assertNotNull(capturedState.get());
            assertTrue(capturedState.get().contains("Run unit tests"));

            var reminderMessages = agent.getMessages().stream()
                    .filter(m -> m.role == RoleType.USER && TranscriptProjection.isSystemReminder(m.getJoinedTextContent()))
                    .toList();
            assertEquals(1, reminderMessages.size());

            var decisionSpan = spans.find("agent.todo_completion_decision").orElseThrow();
            assertEquals("NUDGE_UPDATE", decisionSpan.getAttributes().get(ATTR_OUTCOME));
        } finally {
            tracerProvider.shutdown();
        }
    }

    @Test
    void doesNotNudgeWhenAgentStopsToWaitForUserDecision() {
        var llm = new MockLLMProvider();
        llm.addResponse(toolCallResponse("c1", WriteTodosTool.WT_TOOL_NAME,
                "{\"todos\":[{\"content\":\"Write tech design\",\"status\":\"COMPLETED\"},"
                        + "{\"content\":\"Implement feature\",\"status\":\"PENDING\"}]}",
                ""));
        var longBody = "Section detail. ".repeat(700) + "Please review this design and confirm whether to proceed.";
        llm.addResponse(textResponse(longBody));

        var capturedState = new AtomicReference<String>();
        var decisionCalls = new AtomicInteger();
        DecisionProvider decision = request -> {
            decisionCalls.incrementAndGet();
            capturedState.set(request.state());
            return choiceResponse(TodoCompletionPrompts.LABEL_WAITING, Map.of(
                    TodoCompletionPrompts.LABEL_FORGOT, 0.05,
                    TodoCompletionPrompts.LABEL_PREMATURE, 0.05,
                    TodoCompletionPrompts.LABEL_WAITING, 0.88,
                    TodoCompletionPrompts.LABEL_DEFERRED, 0.02));
        };

        var agent = Agent.builder()
                .llmProvider(llm)
                .toolCalls(List.of(WriteTodosTool.self()))
                .build();
        var context = ExecutionContext.builder().sessionId("s-wait").build();
        context.setDecisionProvider(decision);

        var output = agent.run("Design first, then implement after review", context);

        assertEquals(1, decisionCalls.get());
        assertEquals(longBody, output);
        assertTrue(capturedState.get().contains("Please review this design and confirm whether to proceed."));
    }

    @Test
    void suppressesDeferredSnapshotAcrossSubsequentUnrelatedTurns() {
        var llm = new MockLLMProvider();
        llm.addResponse(toolCallResponse("c1", WriteTodosTool.WT_TOOL_NAME,
                "{\"todos\":[{\"content\":\"Deploy to prod\",\"status\":\"PENDING\"}]}", ""));
        llm.addResponse(textResponse("Ready to deploy—please confirm."));
        llm.addResponse(textResponse("You can use JsonUtil.fromJson with TypeReference."));
        llm.addResponse(textResponse("Java 21 virtual threads are lightweight."));

        var decisionCalls = new AtomicInteger();
        DecisionProvider decision = request -> {
            int call = decisionCalls.incrementAndGet();
            if (call == 1) {
                return choiceResponse(TodoCompletionPrompts.LABEL_WAITING, Map.of(
                        TodoCompletionPrompts.LABEL_FORGOT, 0.02,
                        TodoCompletionPrompts.LABEL_PREMATURE, 0.03,
                        TodoCompletionPrompts.LABEL_WAITING, 0.93,
                        TodoCompletionPrompts.LABEL_DEFERRED, 0.02));
            }
            return choiceResponse(TodoCompletionPrompts.LABEL_DEFERRED, Map.of(
                    TodoCompletionPrompts.LABEL_FORGOT, 0.05,
                    TodoCompletionPrompts.LABEL_PREMATURE, 0.05,
                    TodoCompletionPrompts.LABEL_WAITING, 0.05,
                    TodoCompletionPrompts.LABEL_DEFERRED, 0.85));
        };

        var agent = Agent.builder()
                .llmProvider(llm)
                .toolCalls(List.of(WriteTodosTool.self()))
                .build();
        var context = ExecutionContext.builder().sessionId("s-deferred").build();
        context.setDecisionProvider(decision);

        agent.run("Deploy the service", context);
        assertEquals(1, decisionCalls.get());

        agent.run("Hold off on deploying. How does JsonUtil parse generics?", context);
        assertEquals(2, decisionCalls.get());

        agent.run("And what about virtual threads?", context);
        assertEquals(2, decisionCalls.get());
    }

    @Test
    void capsNudgeAtOncePerRunWhenWeakModelIgnoresReminder() {
        var llm = new MockLLMProvider();
        llm.addResponse(toolCallResponse("c1", WriteTodosTool.WT_TOOL_NAME,
                "{\"todos\":[{\"content\":\"Step 1\",\"status\":\"IN_PROGRESS\"}]}", ""));
        llm.addResponse(textResponse("All done!"));
        llm.addResponse(textResponse("Yes, everything is finished!"));

        var decisionCalls = new AtomicInteger();
        DecisionProvider decision = request -> {
            decisionCalls.incrementAndGet();
            return choiceResponse(TodoCompletionPrompts.LABEL_PREMATURE, Map.of(
                    TodoCompletionPrompts.LABEL_FORGOT, 0.35,
                    TodoCompletionPrompts.LABEL_PREMATURE, 0.40,
                    TodoCompletionPrompts.LABEL_WAITING, 0.15,
                    TodoCompletionPrompts.LABEL_DEFERRED, 0.10));
        };

        var agent = Agent.builder()
                .llmProvider(llm)
                .toolCalls(List.of(WriteTodosTool.self()))
                .build();
        var context = ExecutionContext.builder().sessionId("s-cap").build();
        context.setDecisionProvider(decision);

        var output = agent.run("Do step 1", context);

        assertEquals(1, decisionCalls.get());
        assertTrue(output.contains("Yes, everything is finished!"));
    }

    @Test
    void supportsTaskV2ToolsEndToEnd() {
        var store = new InMemoryTaskStore();
        var llm = new MockLLMProvider();
        llm.addResponse(toolCallResponse("c1", WriteTodoTaskTool.TOOL_NAME_CREATE,
                "{\"subject\":\"Fix login\",\"description\":\"Fix bug\"}", ""));
        llm.addResponse(textResponse("Login bug is fixed and verified."));
        llm.addResponse(toolCallResponse("c2", WriteTodoTaskTool.TOOL_NAME_UPDATE,
                "{\"taskId\":\"1\",\"status\":\"completed\"}", ""));
        llm.addResponse(textResponse("Marked task #1 completed."));

        DecisionProvider decision = request -> choiceResponse(TodoCompletionPrompts.LABEL_FORGOT, Map.of(
                TodoCompletionPrompts.LABEL_FORGOT, 0.90,
                TodoCompletionPrompts.LABEL_PREMATURE, 0.05,
                TodoCompletionPrompts.LABEL_WAITING, 0.03,
                TodoCompletionPrompts.LABEL_DEFERRED, 0.02));

        var agent = Agent.builder()
                .llmProvider(llm)
                .toolCalls(WriteTodoTaskTool.self())
                .build();
        var context = ExecutionContext.builder()
                .sessionId("s-v2")
                .todoStoreFactory(ignored -> store)
                .build();
        context.setDecisionProvider(decision);

        agent.run("Fix login", context);

        assertEquals("completed", store.read("1").status);
    }

    @Test
    void allowsStopWhenWaitingForExternalBackgroundWorkWithoutSuppressingSnapshot() {
        var llm = new MockLLMProvider();
        llm.addResponse(toolCallResponse("c1", WriteTodosTool.WT_TOOL_NAME,
                "{\"todos\":[{\"content\":\"Accept agy diff\",\"status\":\"PENDING\"}]}", ""));
        llm.addResponse(textResponse("agy is still building in a detached worktree; nothing to do until it finishes."));
        llm.addResponse(textResponse("Still waiting for the detached build to finish."));

        var decisionCalls = new AtomicInteger();
        var capturedState = new AtomicReference<String>();
        DecisionProvider decision = request -> {
            decisionCalls.incrementAndGet();
            capturedState.set(request.state());
            return choiceResponse(TodoCompletionPrompts.LABEL_BACKGROUND, Map.of(
                    TodoCompletionPrompts.LABEL_FORGOT, 0.02,
                    TodoCompletionPrompts.LABEL_PREMATURE, 0.04,
                    TodoCompletionPrompts.LABEL_WAITING, 0.03,
                    TodoCompletionPrompts.LABEL_BACKGROUND, 0.89,
                    TodoCompletionPrompts.LABEL_DEFERRED, 0.02));
        };

        var agent = Agent.builder()
                .llmProvider(llm)
                .toolCalls(List.of(WriteTodosTool.self()))
                .build();
        var context = ExecutionContext.builder().sessionId("s-background").build();
        context.setDecisionProvider(decision);

        agent.run("Hand the batch to agy and accept the diff", context);
        assertEquals(1, decisionCalls.get());

        agent.run("Any news?", context);
        assertEquals(2, decisionCalls.get(), "waiting for external work must not suppress the snapshot");

        var reminderMessages = agent.getMessages().stream()
                .filter(m -> m.role == RoleType.USER && TranscriptProjection.isSystemReminder(m.getJoinedTextContent()))
                .toList();
        assertTrue(reminderMessages.isEmpty());
        assertNotNull(capturedState.get());
        assertTrue(capturedState.get().contains("\"in_session_background_work_active\":false"));
    }

    @Test
    void questionOffersBackgroundWorkLabelAndStateCarriesInSessionFact() {
        var question = TodoCompletionPrompts.buildQuestion(TodoSnapshot.TodoSource.WRITE_TODOS);
        assertEquals(5, question.criteria().size());
        assertTrue(question.criteria().containsKey(TodoCompletionPrompts.LABEL_BACKGROUND));
        assertTrue(question.instructions().contains(TodoCompletionPrompts.STATE_FIELD_BACKGROUND_ACTIVE));

        var backgroundCriteria = question.criteria().get(TodoCompletionPrompts.LABEL_BACKGROUND);
        assertTrue(backgroundCriteria.contains(TodoCompletionPrompts.STATE_FIELD_BACKGROUND_ACTIVE));
        assertTrue(backgroundCriteria.contains(TodoCompletionPrompts.LABEL_PREMATURE),
                "background label must defer to premature when remaining items are still actionable");
        assertTrue(question.instructions().contains("outranks waiting for an external job"),
                "instructions must state that actionable work outranks waiting for an external job");

        var snapshot = new TodoSnapshot(TodoSnapshot.TodoSource.WRITE_TODOS,
                List.of(new TodoSnapshot.TodoEntry("1", "Accept agy diff", "pending", false)), "fp", true);
        var state = TodoCompletionPrompts.buildStateJson(snapshot, List.of(), "waiting for the build", false);
        assertTrue(state.contains("\"in_session_background_work_active\":false"));
    }

    @Test
    void skipsDecisionWhenUnavailableSubagentAsyncBusyErrorsOrLowTurnBudget() {
        verifySkipsWhenProviderUnavailable();
        verifyFailsOpenOnDecisionException();
        verifySkipsWhenOpenAsyncTaskExists();
        verifySkipsInsideSubagentAndLowTurnBudget();
    }

    private void verifySkipsWhenProviderUnavailable() {
        var llm = new MockLLMProvider();
        llm.addResponse(toolCallResponse("c1", WriteTodosTool.WT_TOOL_NAME,
                "{\"todos\":[{\"content\":\"Task\",\"status\":\"PENDING\"}]}", ""));
        llm.addResponse(textResponse("Done."));

        var called = new AtomicInteger();
        var unavailableProvider = new DecisionProvider() {
            @Override
            public boolean isAvailable() {
                return false;
            }

            @Override
            public DecisionResponse decide(DecisionRequest request) {
                called.incrementAndGet();
                throw new AssertionError("should not be called");
            }
        };

        var agent = Agent.builder().llmProvider(llm).toolCalls(List.of(WriteTodosTool.self())).build();
        var context = ExecutionContext.builder().sessionId("s-unavail").build();
        context.setDecisionProvider(unavailableProvider);
        assertEquals("Done.", agent.run("Do task", context));
        assertEquals(0, called.get());
    }

    private void verifyFailsOpenOnDecisionException() {
        var llm = new MockLLMProvider();
        llm.addResponse(toolCallResponse("c1", WriteTodosTool.WT_TOOL_NAME,
                "{\"todos\":[{\"content\":\"Task\",\"status\":\"PENDING\"}]}", ""));
        llm.addResponse(textResponse("Done."));

        DecisionProvider failingProvider = new DecisionProvider() {
            @Override
            public DecisionResponse decide(DecisionRequest request) {
                throw new DecisionException(503, "overloaded", "upstream overloaded");
            }

            @Override
            public DecisionResponse decide(DecisionRequest request, DecisionOptions options) {
                throw new DecisionException(503, "overloaded", "upstream overloaded");
            }
        };

        var agent = Agent.builder().llmProvider(llm).toolCalls(List.of(WriteTodosTool.self())).build();
        var context = ExecutionContext.builder().sessionId("s-failopen").build();
        context.setDecisionProvider(failingProvider);
        assertEquals("Done.", agent.run("Do task", context));
    }

    private void verifySkipsWhenOpenAsyncTaskExists() {
        var memPersistence = new MapPersistenceProvider();
        var asyncManager = new ToolCallAsyncTaskManager(memPersistence);
        var tool = WriteTodosTool.self();
        asyncManager.registerTool(tool);
        var fc = FunctionCall.of("bg-1", "function", WriteTodosTool.WT_TOOL_NAME, "{}");
        var pending = ToolCallResult.pending("st-123", "Async task submitted").withStats("sandboxTask", Boolean.TRUE);
        asyncManager.storeTask(new ToolCallAsyncTask("st-123", tool, fc, pending), "s-async");

        var llm = new MockLLMProvider();
        llm.addResponse(toolCallResponse("c1", WriteTodosTool.WT_TOOL_NAME,
                "{\"todos\":[{\"content\":\"Run batch job\",\"status\":\"IN_PROGRESS\"}]}", ""));
        llm.addResponse(textResponse("Background job st-123 is running; waiting for notification."));

        var called = new AtomicInteger();
        DecisionProvider decision = request -> {
            called.incrementAndGet();
            throw new AssertionError("must not call decision while async task is open");
        };

        var agent = Agent.builder().llmProvider(llm).toolCalls(List.of(tool)).build();
        var context = ExecutionContext.builder().sessionId("s-async").asyncTaskManager(asyncManager).build();
        context.setDecisionProvider(decision);
        agent.run("Run batch job", context);
        assertEquals(0, called.get());
    }

    private void verifySkipsInsideSubagentAndLowTurnBudget() {
        var called = new AtomicInteger();
        DecisionProvider decision = request -> {
            called.incrementAndGet();
            throw new AssertionError("must not be called");
        };

        var subLlm = new MockLLMProvider();
        subLlm.addResponse(toolCallResponse("c1", WriteTodosTool.WT_TOOL_NAME,
                "{\"todos\":[{\"content\":\"Subtask\",\"status\":\"PENDING\"}]}", ""));
        subLlm.addResponse(textResponse("Subagent finished."));
        var subAgent = Agent.builder().llmProvider(subLlm).toolCalls(List.of(WriteTodosTool.self())).build();
        var subContext = ExecutionContext.builder().sessionId("subagent:child-1").build();
        subContext.setDecisionProvider(decision);
        subAgent.run("Subtask", subContext);
        assertEquals(0, called.get());

        var tightLlm = new MockLLMProvider();
        tightLlm.addResponse(toolCallResponse("c1", WriteTodosTool.WT_TOOL_NAME,
                "{\"todos\":[{\"content\":\"Tight\",\"status\":\"PENDING\"}]}", ""));
        tightLlm.addResponse(textResponse("Stopped on turn 2 of 3."));
        var tightAgent = Agent.builder().llmProvider(tightLlm).maxTurn(3).toolCalls(List.of(WriteTodosTool.self())).build();
        var tightCtx = ExecutionContext.builder().sessionId("s-tight").build();
        tightCtx.setDecisionProvider(decision);
        assertEquals("Stopped on turn 2 of 3.", tightAgent.run("Tight", tightCtx));
        assertEquals(0, called.get());

        var disabledLlm = new MockLLMProvider();
        disabledLlm.addResponse(toolCallResponse("c1", WriteTodosTool.WT_TOOL_NAME,
                "{\"todos\":[{\"content\":\"Off\",\"status\":\"PENDING\"}]}", ""));
        disabledLlm.addResponse(textResponse("Done."));
        var disabledAgent = Agent.builder()
                .llmProvider(disabledLlm)
                .todoCompletionGuard(false)
                .toolCalls(List.of(WriteTodosTool.self()))
                .build();
        var disabledCtx = ExecutionContext.builder().sessionId("s-off").build();
        disabledCtx.setDecisionProvider(decision);
        disabledAgent.run("Off", disabledCtx);
        assertEquals(0, called.get());
    }

    private static final class InMemoryTaskStore implements TodoStore {
        private final Map<String, WriteTodoTaskTool.TaskEntity> tasks = new LinkedHashMap<>();
        private int seq;

        @Override
        @SuppressFBWarnings("CFS_CONFUSING_FUNCTION_SEMANTICS")
        public WriteTodoTaskTool.TaskEntity create(WriteTodoTaskTool.TaskEntity task) {
            var id = String.valueOf(++seq);
            task.id = id;
            tasks.put(id, JsonUtil.fromJson(WriteTodoTaskTool.TaskEntity.class, JsonUtil.toJson(task)));
            return task;
        }

        @Override
        public WriteTodoTaskTool.TaskEntity read(String taskId) {
            return tasks.get(taskId);
        }

        @Override
        public void write(String taskId, WriteTodoTaskTool.TaskEntity task) {
            tasks.put(taskId, task);
        }

        @Override
        public void delete(String taskId) {
            tasks.remove(taskId);
        }

        @Override
        public List<WriteTodoTaskTool.TaskEntity> listAll() {
            return new ArrayList<>(tasks.values());
        }

        @Override
        public void cleanup() {
            tasks.clear();
        }
    }

    private static final class MapPersistenceProvider implements PersistenceProvider {
        private final Map<String, String> data = new ConcurrentHashMap<>();

        @Override
        public void save(String id, String context) {
            data.put(id, context);
        }

        @Override
        public void clear() {
            data.clear();
        }

        @Override
        public void delete(List<String> ids) {
            ids.forEach(data::remove);
        }

        @Override
        public Optional<String> load(String id) {
            return Optional.ofNullable(data.get(id));
        }

        @Override
        public Map<String, String> loadAll(String prefix) {
            var result = new LinkedHashMap<String, String>();
            data.forEach((k, v) -> {
                if (k.startsWith(prefix)) result.put(k, v);
            });
            return result;
        }
    }
}
