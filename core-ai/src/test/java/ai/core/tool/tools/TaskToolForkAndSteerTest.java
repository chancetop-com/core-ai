package ai.core.tool.tools;

import ai.core.agent.Agent;
import ai.core.agent.ExecutionContext;
import ai.core.agent.SubAgentConfig;
import ai.core.agent.profile.AgentProfile;
import ai.core.agent.profile.AgentProfileProvider;
import ai.core.agent.profile.AgentProfileRegistry;
import ai.core.llm.domain.Choice;
import ai.core.llm.domain.CompletionRequest;
import ai.core.llm.domain.CompletionResponse;
import ai.core.llm.domain.Content;
import ai.core.llm.domain.FinishReason;
import ai.core.llm.domain.FunctionCall;
import ai.core.llm.domain.Message;
import ai.core.llm.domain.RoleType;
import ai.core.llm.domain.Usage;
import ai.core.llm.providers.MockLLMProvider;
import ai.core.llm.streaming.StreamingCallback;
import ai.core.session.BackgroundTaskManager;
import ai.core.session.SessionCommandQueue;
import ai.core.session.permission.PermissionMode;
import ai.core.tool.ToolCall;
import ai.core.tool.ToolCallResult;
import ai.core.tool.registry.ListToolProvider;
import ai.core.tool.registry.ToolRegistry;
import ai.core.tool.subagent.SubagentOutputSink;
import ai.core.tool.subagent.SubagentOutputSinkFactory;
import ai.core.utils.JsonUtil;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Verifies forked-context subagent snapshots, mid-flight steering of running background subagents,
 * and parent PermissionMode propagation in TaskTool.
 *
 * @author Stephen
 */
class TaskToolForkAndSteerTest {
    private static CompletionResponse textResponse(String content) {
        return CompletionResponse.of(
                List.of(Choice.of(FinishReason.STOP, Message.of(RoleType.ASSISTANT, content))),
                new Usage(10, 20, 30)
        );
    }

    private static CompletionResponse toolCallResponse(String callId, String toolName, String argumentsJson) {
        var call = FunctionCall.of(callId, "function", toolName, argumentsJson);
        var msg = Message.of(RoleType.ASSISTANT, "", "assistant", null, List.of(call));
        return CompletionResponse.of(
                List.of(Choice.of(FinishReason.TOOL_CALLS, msg)),
                new Usage(10, 20, 30)
        );
    }

    private static AgentProfile exploreProfile() {
        return new AgentProfile()
                .name("explore")
                .description("Explores the codebase")
                .systemPrompt("You are an explorer subagent.")
                .source("test");
    }

    private static ExecutionContext buildContext(RecordingLLMProvider subProvider, ToolCall... tools) {
        var toolRegistry = new ToolRegistry();
        toolRegistry.registerProvider(ListToolProvider.of(List.of(tools)));
        var profileRegistry = new AgentProfileRegistry();
        profileRegistry.addProvider(new SingleProfileProvider(exploreProfile()));

        var context = ExecutionContext.builder()
                .sessionId("fork-steer-test")
                .build();
        context.setLlmProvider(new MockLLMProvider());
        context.setToolRegistry(toolRegistry);
        context.setAgentProfileRegistry(profileRegistry);
        context.setSubAgentConfigs(Map.of("explore", new SubAgentConfig().llmProvider(subProvider)));
        return context;
    }

    private static void awaitNotRunning(ExecutionContext context, String taskId) {
        var deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
        while (context.getSubagentThreads().find(taskId).orElseThrow().isRunning() && System.nanoTime() < deadline) {
            try {
                Thread.sleep(20);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
    }

    @Test
    void snapshotStripsSystemAndTrimsTrailingIncompleteToolTurn() {
        var completedCall = FunctionCall.of("call_1", "function", "read_file", "{\"path\":\"a.txt\"}");
        var inFlightCall1 = FunctionCall.of("call_2", "function", "task", "{\"prompt\":\"sub\"}");
        var inFlightCall2 = FunctionCall.of("call_3", "function", "read_file", "{\"path\":\"b.txt\"}");

        var parentMessages = List.of(
                Message.of(RoleType.SYSTEM, "Parent system prompt"),
                Message.of(RoleType.USER, "Check a.txt"),
                Message.of(RoleType.ASSISTANT, "", "assistant", null, List.of(completedCall)),
                Message.of(RoleType.TOOL, "content of a.txt", "read_file", "call_1", null),
                Message.of(RoleType.ASSISTANT, "Done reading a.txt"),
                Message.of(RoleType.USER, "Now delegate"),
                Message.of(RoleType.ASSISTANT, "", "assistant", null, List.of(inFlightCall1, inFlightCall2)),
                Message.of(RoleType.TOOL, "content of b.txt", "read_file", "call_3", null)
        );

        var forked = SubagentContextForker.snapshotParentPrefix(parentMessages);

        assertEquals(5, forked.size());
        assertEquals(RoleType.USER, forked.get(0).role);
        assertEquals("Check a.txt", forked.get(0).getTextContent());
        assertEquals(RoleType.ASSISTANT, forked.get(1).role);
        assertEquals("call_1", forked.get(1).toolCalls.getFirst().id);
        assertEquals(RoleType.TOOL, forked.get(2).role);
        assertEquals("call_1", forked.get(2).toolCallId);
        assertEquals(RoleType.ASSISTANT, forked.get(3).role);
        assertEquals("Done reading a.txt", forked.get(3).getTextContent());
        assertEquals(RoleType.USER, forked.get(4).role);
        assertEquals("Now delegate", forked.get(4).getTextContent());
    }

    @Test
    void snapshotPreservesCompletedTrailingToolTurnAndDropsOrphans() {
        var call1 = FunctionCall.of("call_done_1", "function", "grep", "{}");
        var call2 = FunctionCall.of("call_done_2", "function", "glob", "{}");
        var parentMessages = List.of(
                Message.of(RoleType.TOOL, "orphan", "old_tool", "call_orphan", null),
                Message.of(RoleType.USER, "Search"),
                Message.of(RoleType.ASSISTANT, "", "assistant", null, List.of(call1, call2)),
                Message.of(RoleType.TOOL, "grep out", "grep", "call_done_1", null),
                Message.of(RoleType.TOOL, "glob out", "glob", "call_done_2", null)
        );

        var forked = SubagentContextForker.snapshotParentPrefix(parentMessages);

        assertEquals(4, forked.size());
        assertEquals(RoleType.USER, forked.get(0).role);
        assertEquals(RoleType.ASSISTANT, forked.get(1).role);
        assertEquals(RoleType.TOOL, forked.get(2).role);
        assertEquals(RoleType.TOOL, forked.get(3).role);
    }

    @Test
    void snapshotDeepCopiesMessagesSoMutationsDoNotAffectParent() {
        var parentMsg = new Message();
        parentMsg.role = RoleType.ASSISTANT;
        parentMsg.content = new ArrayList<>(List.of(Content.of("original text")));
        var call = FunctionCall.of("call_x", "function", "tool_x", "{\"k\":\"v\"}");
        var nested = new HashMap<String, Object>();
        nested.put("sig", "abc");
        call.extraContent = new HashMap<>(Map.of("google", nested));
        parentMsg.toolCalls = new ArrayList<>(List.of(call));
        var toolMsg = Message.of(RoleType.TOOL, "ok", "tool_x", "call_x", null);

        var forked = SubagentContextForker.snapshotParentPrefix(List.of(parentMsg, toolMsg));

        assertEquals(2, forked.size());
        var copy = forked.getFirst();
        assertNotSame(parentMsg, copy);
        assertNotSame(parentMsg.content, copy.content);
        assertNotSame(parentMsg.toolCalls, copy.toolCalls);

        copy.content.getFirst().text = "mutated";
        copy.content.add(Content.of("extra"));
        copy.toolCalls.getFirst().function.arguments = "{\"k\":\"mutated\"}";
        @SuppressWarnings("unchecked")
        var copiedGoogle = (Map<String, Object>) copy.toolCalls.getFirst().extraContent.get("google");
        copiedGoogle.put("sig", "changed");

        assertEquals("original text", parentMsg.getTextContent());
        assertEquals(1, parentMsg.content.size());
        assertEquals("{\"k\":\"v\"}", parentMsg.toolCalls.getFirst().function.arguments);
        assertEquals("abc", nested.get("sig"));
    }

    @Test
    void forkedSubagentSeesParentHistoryAndKeepsOwnSystemPrompt() {
        var parentProvider = new RecordingLLMProvider();
        var subProvider = new RecordingLLMProvider();
        subProvider.addResponse(textResponse("The secret code is BLUE-42."));

        var taskArgs = JsonUtil.toJson(Map.of(
                "subagent_type", "explore",
                "description", "recall secret",
                "prompt", "What secret code was mentioned earlier?",
                "fork_context", true
        ));
        parentProvider.addResponse(textResponse("Understood, I noted BLUE-42."));
        parentProvider.addResponse(toolCallResponse("call_task_fork", TaskTool.TOOL_NAME, taskArgs));
        parentProvider.addResponse(textResponse("Explorer confirmed BLUE-42."));

        var taskTool = TaskTool.builder().build();
        var context = buildContext(subProvider, taskTool);
        context.setLlmProvider(parentProvider);

        var parentAgent = Agent.builder()
                .name("parent")
                .systemPrompt("You are the parent coordinator.")
                .llmProvider(parentProvider)
                .toolCalls(List.of(taskTool))
                .build();

        parentAgent.run("Remember this secret code: BLUE-42.", context);
        var finalOutput = parentAgent.run("Ask explore to verify the secret code.", context);

        assertEquals("Explorer confirmed BLUE-42.", finalOutput);
        assertEquals(1, subProvider.capturedMessages.size());
        var subMessages = subProvider.capturedMessages.getFirst();
        assertEquals(RoleType.SYSTEM, subMessages.getFirst().role);
        assertTrue(subMessages.getFirst().getTextContent().contains("You are an explorer subagent."),
                "Subagent must keep its own system prompt at index 0, actual: " + subMessages.getFirst().getTextContent());
        assertFalse(subMessages.getFirst().getTextContent().contains("parent coordinator"),
                "Parent system prompt must not leak into forked subagent");

        var texts = subMessages.stream().map(Message::getTextContent).filter(Objects::nonNull).toList();
        assertTrue(texts.stream().anyMatch(t -> t.contains("Remember this secret code: BLUE-42.")),
                "Forked subagent must see parent user turn, actual: " + texts);
        assertTrue(texts.stream().anyMatch(t -> t.contains("Understood, I noted BLUE-42.")),
                "Forked subagent must see parent assistant turn, actual: " + texts);
        assertTrue(texts.getLast().contains("What secret code was mentioned earlier?"),
                "Subagent's own prompt must be the final user message, actual: " + texts);
    }

    @Test
    void forkContextIsIgnoredWhenContinuingExistingTaskId() {
        var subProvider = new RecordingLLMProvider();
        subProvider.addResponse(textResponse("first answer"));
        subProvider.addResponse(textResponse("second answer"));

        var context = buildContext(subProvider);
        context.setParentMessagesSupplier(() -> List.of(
                Message.of(RoleType.USER, "Parent turn that should not be injected on continuation")));
        var taskTool = TaskTool.builder().build();

        var first = taskTool.execute(JsonUtil.toJson(Map.of(
                "subagent_type", "explore",
                "description", "fresh start",
                "prompt", "initial task",
                "task_id", "sa-no-refork"
        )), context);
        assertTrue(first.isCompleted(), first.getResult());

        var second = taskTool.execute(JsonUtil.toJson(Map.of(
                "description", "continue with fork_context flag",
                "prompt", "follow up task",
                "task_id", "sa-no-refork",
                "fork_context", true
        )), context);
        assertTrue(second.isCompleted(), second.getResult());

        var secondTexts = subProvider.capturedMessages.get(1).stream()
                .map(Message::getTextContent)
                .filter(Objects::nonNull)
                .toList();
        assertFalse(secondTexts.stream().anyMatch(t -> t.contains("Parent turn that should not be injected")),
                "fork_context must be ignored when continuing an existing task_id, actual: " + secondTexts);
    }

    @Test
    void runningBackgroundSubagentReceivesSteeringMessageOnNextTurn() throws Exception {
        var toolStarted = new CountDownLatch(1);
        var allowToolFinish = new CountDownLatch(1);
        var slowTool = new LatchTool("slow_step", toolStarted, allowToolFinish);

        var subProvider = new RecordingLLMProvider();
        subProvider.addResponse(toolCallResponse("call_sub_1", "slow_step", "{}"));
        subProvider.addResponse(textResponse("Adjusted plan to focus on option B."));

        var context = buildContext(subProvider, slowTool);
        var taskManager = new BackgroundTaskManager(new SessionCommandQueue(), new InMemorySinkFactory(), "fork-steer-test", event -> { });
        context.setTaskManager(taskManager);
        var taskTool = TaskTool.builder().build();

        var launched = taskTool.execute(JsonUtil.toJson(Map.of(
                "subagent_type", "explore",
                "description", "investigate options",
                "prompt", "Start with option A",
                "task_id", "sa-steer-1",
                "run_in_background", true
        )), context);
        assertTrue(launched.isAsyncLaunched(), launched.getResult());
        assertTrue(toolStarted.await(10, TimeUnit.SECONDS), "Subagent should start executing slow_step");

        var modelSwitchRejected = taskTool.execute(JsonUtil.toJson(Map.of(
                "description", "steer with different model",
                "prompt", "Switch model mid-flight",
                "task_id", "sa-steer-1",
                "model", "different-model",
                "steer", true
        )), context);
        assertTrue(modelSwitchRejected.isFailed(), modelSwitchRejected.getResult());
        assertTrue(modelSwitchRejected.getResult().contains("Cannot switch model"), modelSwitchRejected.getResult());

        var steered = taskTool.execute(JsonUtil.toJson(Map.of(
                "description", "redirect to option B",
                "prompt", "Actually focus on option B instead.",
                "task_id", "sa-steer-1",
                "steer", true
        )), context);
        assertTrue(steered.isCompleted(), steered.getResult());
        assertTrue(steered.getResult().contains("[SUBAGENT_STEERED]"), steered.getResult());

        allowToolFinish.countDown();
        awaitNotRunning(context, "sa-steer-1");

        assertEquals(2, subProvider.capturedMessages.size());
        var secondTurnTexts = subProvider.capturedMessages.get(1).stream()
                .map(Message::getTextContent)
                .filter(Objects::nonNull)
                .toList();
        assertTrue(secondTurnTexts.stream().anyMatch(t -> t.contains("Actually focus on option B instead.")),
                "Subagent next turn must include steered user message, actual: " + secondTurnTexts);
        var thread = context.getSubagentThreads().find("sa-steer-1").orElseThrow();
        assertTrue(thread.lastSummary().contains("Adjusted plan to focus on option B."), thread.lastSummary());

        subProvider.addResponse(textResponse("Idle continuation worked."));
        var afterFinish = taskTool.execute(JsonUtil.toJson(Map.of(
                "description", "steer after finish falls through to continuation",
                "prompt", "One more detail",
                "task_id", "sa-steer-1",
                "steer", true
        )), context);
        assertTrue(afterFinish.isCompleted(), afterFinish.getResult());
        assertTrue(afterFinish.getResult().contains("Idle continuation worked."), afterFinish.getResult());
    }

    @Test
    void permissionModePropagatesFromParentToSubagentContext() {
        var observedModes = new CopyOnWriteArrayList<PermissionMode>();
        var subProvider = new RecordingLLMProvider();
        subProvider.addResponse(toolCallResponse("call_perm_1", "record_mode", "{}"));
        subProvider.addResponse(textResponse("mode recorded"));

        var context = buildContext(subProvider, new RecordPermissionModeTool(observedModes));
        context.setPermissionMode(PermissionMode.PLAN);

        var result = TaskTool.builder().build().execute(JsonUtil.toJson(Map.of(
                "subagent_type", "explore",
                "description", "check permission mode",
                "prompt", "Run record_mode"
        )), context);

        assertTrue(result.isCompleted(), result.getResult());
        assertEquals(List.of(PermissionMode.PLAN), observedModes);
    }

    static class RecordingLLMProvider extends MockLLMProvider {
        final List<List<Message>> capturedMessages = new CopyOnWriteArrayList<>();

        @Override
        protected CompletionResponse doCompletionStream(CompletionRequest request, StreamingCallback callback) {
            capturedMessages.add(new ArrayList<>(request.messages));
            return super.doCompletionStream(request, callback);
        }
    }

    static class LatchTool extends ToolCall {
        private final CountDownLatch started;
        private final CountDownLatch allowFinish;

        LatchTool(String name, CountDownLatch started, CountDownLatch allowFinish) {
            super(name, "waits on latch", List.of());
            this.started = started;
            this.allowFinish = allowFinish;
        }

        @Override
        public ToolCallResult execute(String arguments) {
            started.countDown();
            try {
                allowFinish.await(10, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return ToolCallResult.completed("step done");
        }
    }

    static class RecordPermissionModeTool extends ToolCall {
        private final List<PermissionMode> modes;

        RecordPermissionModeTool(List<PermissionMode> modes) {
            super("record_mode", "records subagent permission mode", List.of());
            this.modes = modes;
        }

        @Override
        public ToolCallResult execute(String arguments) {
            return ToolCallResult.completed("ok");
        }

        @Override
        public ToolCallResult execute(String arguments, ExecutionContext context) {
            modes.add(context.getPermissionMode());
            return ToolCallResult.completed("ok");
        }
    }

    private static final class InMemorySink implements SubagentOutputSink {
        @Override
        public void write(String content) {
        }

        @Override
        public String getReference() {
            return "memory://";
        }

        @Override
        public void close() {
        }
    }

    private static final class InMemorySinkFactory implements SubagentOutputSinkFactory {
        @Override
        public SubagentOutputSink create(String taskId) {
            return new InMemorySink();
        }
    }

    private static final class SingleProfileProvider implements AgentProfileProvider {
        private final AgentProfile profile;

        private SingleProfileProvider(AgentProfile profile) {
            this.profile = profile;
        }

        @Override
        public int priority() {
            return 0;
        }

        @Override
        public List<AgentProfile> provide() {
            return List.of(profile);
        }
    }
}
