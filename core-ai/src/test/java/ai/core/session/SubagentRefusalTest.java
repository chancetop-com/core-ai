package ai.core.session;

import ai.core.agent.Agent;
import ai.core.agent.ExecutionContext;
import ai.core.agent.SubAgentConfig;
import ai.core.agent.profile.AgentProfile;
import ai.core.agent.profile.AgentProfileProvider;
import ai.core.agent.profile.AgentProfileRegistry;
import ai.core.api.server.session.AgentEventListener;
import ai.core.api.server.session.ApprovalDecision;
import ai.core.api.server.session.TaskStatusEvent;
import ai.core.api.server.session.ToolApprovalRequestEvent;
import ai.core.api.server.session.ToolResultEvent;
import ai.core.api.server.session.TurnCompleteEvent;
import ai.core.llm.providers.MockLLMProvider;
import ai.core.llm.domain.AssistantMessage;
import ai.core.llm.domain.Choice;
import ai.core.llm.domain.CompletionRequest;
import ai.core.llm.domain.CompletionResponse;
import ai.core.llm.domain.FinishReason;
import ai.core.llm.domain.FunctionCall;
import ai.core.llm.domain.RoleType;
import ai.core.llm.domain.Usage;
import ai.core.llm.streaming.StreamingCallback;
import ai.core.tool.ToolCall;
import ai.core.tool.ToolCallResult;
import ai.core.tool.registry.ListToolProvider;
import ai.core.tool.registry.ToolRegistry;
import ai.core.tool.subagent.SubagentOutputSink;
import ai.core.tool.tools.TaskTool;
import ai.core.utils.JsonUtil;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A subagent whose call is refused is told so and finishes the rest of its task. A subagent that is cancelled while it
 * waits for the answer must not go on, although the wait ends the same way.
 *
 * @author xander
 */
@Timeout(60)
class SubagentRefusalTest {
    private static final String RISKY = "risky_step";
    private static final String SAFE = "safe_step";

    private final ScriptedProvider main = new ScriptedProvider();
    private final ScriptedProvider sub = new ScriptedProvider();
    private final List<String> executed = new CopyOnWriteArrayList<>();
    private final Listener listener = new Listener();
    private InProcessAgentSession session;

    @AfterEach
    void close() {
        if (session != null) session.close();
    }

    @Test
    void refusedForegroundSubagentFinishesTheRestOfItsTask() throws Exception {
        launch(false);
        sub.call("s1", RISKY).call("s2", SAFE).say("safe step done, risky step was refused");
        main.say("summary");
        start();

        answer("s1", ApprovalDecision.DENY);
        answer("s2", ApprovalDecision.APPROVE);
        await(() -> !listener.turns.isEmpty());

        assertEquals(List.of(SAFE), executed);
        assertTrue(sub.toolResult("s1").startsWith("Error: denied: " + RISKY), sub.toolResult("s1"));
        assertTrue(sub.toolResult("s1").contains("Do not repeat it"), sub.toolResult("s1"));
        assertTrue(main.toolResult("launch").contains("safe step done, risky step was refused"), main.toolResult("launch"));
        assertNotEquals(Boolean.TRUE, listener.turns.getFirst().cancelled);
        assertEquals("denied: " + RISKY, listener.result("s1").result);
        assertEquals("failure", listener.result("s1").status);
    }

    @Test
    void refusedBackgroundSubagentCompletes() throws Exception {
        launch(true);
        sub.call("s1", RISKY).say("report without the risky step");
        main.say("launched").say("noted");
        start();

        answer("s1", ApprovalDecision.DENY);
        await(() -> !listener.tasks.isEmpty());

        assertEquals("completed", listener.tasks.getFirst().status);
        assertTrue(executed.isEmpty());
    }

    @Test
    void savedDenyRuleSkipsOnlyThatCall() throws Exception {
        launch(false);
        sub.call("s1", RISKY).call("s2", SAFE).say("done");
        main.say("summary");
        var rules = new FileRuleBasedPermissionStore(null);
        rules.allow(TaskTool.TOOL_NAME);
        rules.allow(SAFE);
        rules.deny(RISKY);
        start(rules);

        await(() -> !listener.turns.isEmpty());
        assertEquals(List.of(SAFE), executed);
        assertTrue(listener.requests.isEmpty());
        assertTrue(sub.toolResult("s1").contains("a saved permission rule always denies it"), sub.toolResult("s1"));
    }

    @Test
    void oneRefusedCallOfABatchLeavesTheOthers() throws Exception {
        launch(false);
        sub.calls(FunctionCall.of("s1", "function", RISKY, "{}"), FunctionCall.of("s2", "function", SAFE, "{}")).say("done");
        main.say("summary");
        start();

        answer("s1", ApprovalDecision.DENY);
        answer("s2", ApprovalDecision.APPROVE);
        await(() -> !listener.turns.isEmpty());

        assertEquals(List.of(SAFE), executed);
        assertTrue(sub.toolResult("s1").startsWith("Error: denied: "), sub.toolResult("s1"));
        assertEquals("ran " + SAFE, sub.toolResult("s2"));
    }

    @Test
    void cancelledBackgroundSubagentDoesNotGoOn() throws Exception {
        launch(true);
        sub.call("s1", RISKY).say("must never be asked for");
        main.say("launched").say("noted");
        start();
        await(() -> listener.asked("s1"));

        session.cancelBackgroundTasks();
        await(() -> !listener.tasks.isEmpty() && listener.result("s1") != null);
        Thread.sleep(300);

        assertEquals("cancelled", listener.tasks.getFirst().status);
        assertEquals(1, sub.requests.size(), "a cancelled subagent must not call the model again");
        assertTrue(executed.isEmpty());
    }

    @Test
    void refusingTheOwnAgentStillEndsTheTurn() throws Exception {
        main.call("m1", RISKY).say("must never be asked for");
        start();

        answer("m1", ApprovalDecision.DENY);
        await(() -> !listener.turns.isEmpty());

        assertEquals(Boolean.TRUE, listener.turns.getFirst().cancelled);
        assertEquals(1, main.requests.size());
        assertFalse(executed.contains(RISKY));
    }

    private void launch(boolean background) {
        main.calls(FunctionCall.of("launch", "function", TaskTool.TOOL_NAME, JsonUtil.toJson(Map.of("description", "job",
                "prompt", "do it", "subagent_type", "test-agent", "run_in_background", background))));
    }

    private void start() {
        var rules = new FileRuleBasedPermissionStore(null);
        rules.allow(TaskTool.TOOL_NAME);
        start(rules);
    }

    private void start(ToolPermissionStore rules) {
        var tools = List.<ToolCall>of(TaskTool.builder().build(), new StepTool(RISKY, executed), new StepTool(SAFE, executed));
        var registry = new ToolRegistry();
        registry.registerProvider(ListToolProvider.of(tools));
        var agent = Agent.builder().llmProvider(main).maxTurn(10).toolRegistry(registry).build();
        var context = ExecutionContext.builder().sessionId("s").subagentOutputSinkFactory(taskId -> new DiscardingSink()).build();
        var profiles = new AgentProfileRegistry();
        profiles.addProvider(new SingleProfile(new AgentProfile().name("test-agent").description("d").systemPrompt("p").tools(List.of(RISKY, SAFE))));
        context.setAgentProfileRegistry(profiles);
        context.setSubAgentConfigs(Map.of("test-agent", new SubAgentConfig().llmProvider(sub)));
        agent.setExecutionContext(context);
        session = new InProcessAgentSession("s", agent, false, rules);
        session.onEvent(listener);
        session.sendMessage("go");
    }

    private void answer(String callId, ApprovalDecision decision) throws InterruptedException {
        await(() -> listener.asked(callId));
        Thread.sleep(50);
        session.approveToolCall(callId, decision);
    }

    private void await(BooleanSupplier condition) throws InterruptedException {
        for (int i = 0; i < 500; i++) {
            if (condition.getAsBoolean()) return;
            Thread.sleep(20);
        }
        throw new AssertionError("condition not met, asked: " + listener.requests + ", executed: " + executed);
    }

    private static final class StepTool extends ToolCall {
        private final List<String> executed;

        StepTool(String name, List<String> executed) {
            super(name, name, List.of());
            this.executed = executed;
        }

        @Override
        public ToolCallResult execute(String arguments) {
            executed.add(getName());
            return ToolCallResult.completed("ran " + getName());
        }

        @Override
        public String getConcurrencyGroup() {
            return "steps";
        }
    }

    private static final class ScriptedProvider extends MockLLMProvider {
        final List<CompletionRequest> requests = new CopyOnWriteArrayList<>();

        ScriptedProvider call(String id, String tool) {
            return calls(FunctionCall.of(id, "function", tool, "{}"));
        }

        ScriptedProvider calls(FunctionCall... calls) {
            var message = new AssistantMessage();
            message.content = "";
            message.toolCalls = List.of(calls);
            addResponse(CompletionResponse.of(List.of(Choice.of(FinishReason.TOOL_CALLS, message.toMessage())), new Usage(1, 1, 2)));
            return this;
        }

        ScriptedProvider say(String text) {
            var message = new AssistantMessage();
            message.content = text;
            addResponse(CompletionResponse.of(List.of(Choice.of(FinishReason.STOP, message.toMessage())), new Usage(1, 1, 2)));
            return this;
        }

        String toolResult(String callId) {
            return requests.getLast().messages.stream().filter(message -> message.role == RoleType.TOOL && callId.equals(message.toolCallId))
                    .findFirst().orElseThrow().getTextContent();
        }

        @Override
        protected CompletionResponse doCompletionStream(CompletionRequest request, StreamingCallback callback) {
            requests.add(CompletionRequest.of(List.copyOf(request.messages), null, null, null, null));
            var response = super.doCompletionStream(request, callback);
            if (callback != null) callback.onComplete();
            return response;
        }
    }

    private static final class Listener implements AgentEventListener {
        final List<ToolApprovalRequestEvent> requests = new CopyOnWriteArrayList<>();
        final List<ToolResultEvent> results = new CopyOnWriteArrayList<>();
        final List<TurnCompleteEvent> turns = new CopyOnWriteArrayList<>();
        final List<TaskStatusEvent> tasks = new CopyOnWriteArrayList<>();

        boolean asked(String callId) {
            return requests.stream().anyMatch(request -> callId.equals(request.callId));
        }

        ToolResultEvent result(String callId) {
            return results.stream().filter(result -> callId.equals(result.callId)).findFirst().orElse(null);
        }

        @Override
        public void onToolApprovalRequest(ToolApprovalRequestEvent event) {
            requests.add(event);
        }

        @Override
        public void onToolResult(ToolResultEvent event) {
            results.add(event);
        }

        @Override
        public void onTurnComplete(TurnCompleteEvent event) {
            turns.add(event);
        }

        @Override
        public void onTaskStatus(TaskStatusEvent event) {
            tasks.add(event);
        }
    }

    private record SingleProfile(AgentProfile profile) implements AgentProfileProvider {
        @Override
        public List<AgentProfile> provide() {
            return List.of(profile);
        }

        @Override
        public int priority() {
            return 0;
        }
    }

    private static final class DiscardingSink implements SubagentOutputSink {
        @Override
        public void write(String content) {
        }

        @Override
        public String getReference() {
            return null;
        }

        @Override
        public void close() {
        }
    }
}
