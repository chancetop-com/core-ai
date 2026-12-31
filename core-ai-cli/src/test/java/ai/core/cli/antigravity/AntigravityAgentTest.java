package ai.core.cli.antigravity;

import ai.core.agent.AttachedContent;
import ai.core.api.server.session.AgentEvent;
import ai.core.api.server.session.AgentEventListener;
import ai.core.api.server.session.ApprovalDecision;
import ai.core.api.server.session.ErrorEvent;
import ai.core.api.server.session.ReasoningCompleteEvent;
import ai.core.api.server.session.SessionStatus;
import ai.core.api.server.session.StatusChangeEvent;
import ai.core.api.server.session.TextChunkEvent;
import ai.core.api.server.session.ToolApprovalRequestEvent;
import ai.core.api.server.session.ToolResultEvent;
import ai.core.api.server.session.ToolStartEvent;
import ai.core.api.server.session.TurnCompleteEvent;
import ai.core.llm.domain.Message;
import ai.core.llm.domain.RoleType;
import ai.core.session.FileSessionPersistence;
import ai.core.session.InMemoryToolPermissionStore;
import ai.core.session.InProcessAgentSession;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Timeout(60)
class AntigravityAgentTest {
    private static final String RUN = "'toolCallId':'call-1','name':'run_command','kind':'execute','title':'echo hi > b.txt',"
            + "'rawInput':{'CommandLine':'echo hi > b.txt','WaitMsBeforeAsync':5000,'toolSummary':'Write b.txt'}";

    @TempDir
    Path workspace;
    private final FakeAgy agy = new FakeAgy();
    private final InMemoryToolPermissionStore rules = new InMemoryToolPermissionStore();
    private final BlockingQueue<AgentEvent> events = new LinkedBlockingQueue<>();
    private AntigravityAgent runner;
    private InProcessAgentSession session;

    @BeforeEach
    void open() {
        openSession(false);
    }

    @AfterEach
    void close() {
        session.close();
        runner.close();
        // the turn thread still saves the chat into the directory JUnit is about to delete
        session.awaitTurnEnd(5_000);
    }

    private void openSession(boolean fullAccess) {
        var chats = new AntigravityChats(workspace, workspace, new FileSessionPersistence(workspace.toString()));
        runner = new AntigravityAgent("chat-1", workspace, chats.sessions(), agy, workspace.resolve("allowed.json"));
        var agent = chats.agent("chat-1", runner, new AntigravityConnection("gemini-default"));
        agent.setModel("gemini-default");
        session = new InProcessAgentSession("chat-1", agent, fullAccess, rules);
        runner.bind(session.permissions());
        session.onEvent(new Listener(events));
    }

    private <T extends AgentEvent> T next(Class<T> type) throws InterruptedException {
        var event = events.poll(20, TimeUnit.SECONDS);
        assertNotNull(event, "expected " + type.getSimpleName());
        assertEquals(type, event.getClass(), () -> event instanceof ErrorEvent error ? error.message : event.toString());
        return type.cast(event);
    }

    @Test
    void streamsAReplyAndCountsItsTokens() throws InterruptedException {
        agy.script = fake -> {
            fake.update("{'sessionUpdate':'agent_thought_chunk','content':{'type':'text','text':'Hm.'},'messageId':'step-1'}");
            fake.update("{'sessionUpdate':'something_new','value':[1]}");
            fake.update("{'sessionUpdate':'agent_message_chunk','content':{'type':'text','text':'Hel'},'messageId':'step-2'}");
            fake.update("{'sessionUpdate':'agent_message_chunk','content':{'type':'text','text':'lo'},'messageId':'step-2'}");
            fake.endPrompt("end_turn");
        };

        session.sendMessage("hi");

        assertEquals("Hm.", next(ReasoningCompleteEvent.class).reasoning);
        assertEquals("Hel", next(TextChunkEvent.class).chunk);
        assertEquals("lo", next(TextChunkEvent.class).chunk);
        var end = next(TurnCompleteEvent.class);
        assertEquals("Hello", end.output);
        assertEquals(400, end.inputTokens);
        assertEquals(300, end.cachedTokens);
        assertEquals(20, end.outputTokens);
        assertEquals(0, end.costUsd);
        assertEquals(List.of(RoleType.USER, RoleType.ASSISTANT), session.agent().getMessages().stream().map(message -> message.role).toList());
        assertEquals("hi", agy.awaitMethod("session/prompt").at("/params/prompt/0/text").asText());
        assertEquals(workspace.toString(), agy.awaitMethod("session/new").at("/params/cwd").asText());
    }

    @Test
    void asksTheUserAndPassesTheAnswerOn() throws InterruptedException {
        var answers = new LinkedBlockingQueue<String>();
        agy.script = fake -> {
            fake.update("{'sessionUpdate':'tool_call','status':'in_progress'," + RUN + "}");
            var answer = fake.askPermission("{'status':'pending'," + RUN + "}");
            answers.add(answer);
            var status = "allow".equals(answer) ? "completed" : "failed";
            fake.update("{'sessionUpdate':'tool_call_update','status':'" + status + "','rawOutput':{'output':'done','exit_code':0}," + RUN + "}");
            fake.update("{'sessionUpdate':'agent_message_chunk','content':{'type':'text','text':'ok'},'messageId':'step-3'}");
            fake.endPrompt("end_turn");
        };

        session.sendMessage("write");
        var start = next(ToolStartEvent.class);
        assertEquals("run_bash_command", start.toolName);
        assertEquals(FakeAgy.json("{'command':'echo hi > b.txt','description':'Write b.txt'}").toString(), start.arguments);
        assertEquals("call-1", next(ToolApprovalRequestEvent.class).callId);
        session.approveToolCall("call-1", ApprovalDecision.APPROVE);
        assertEquals("allow", answers.poll(10, TimeUnit.SECONDS));
        var result = next(ToolResultEvent.class);
        assertEquals("success", result.status);
        assertEquals("done", result.result);
        next(TextChunkEvent.class);
        next(TurnCompleteEvent.class);
    }

    @Test
    void refusingACallDoesNotEndTheTurn() throws InterruptedException {
        agy.script = fake -> {
            var answer = fake.askPermission("{'status':'pending'," + RUN + "}");
            fake.update("{'sessionUpdate':'tool_call_update','status':'failed','rawOutput':'user denied permission'," + RUN + "}");
            fake.update("{'sessionUpdate':'agent_message_chunk','content':{'type':'text','text':'" + answer + "'},'messageId':'step-3'}");
            fake.endPrompt("end_turn");
        };

        session.sendMessage("write");
        next(ToolStartEvent.class);
        next(ToolApprovalRequestEvent.class);
        session.approveToolCall("call-1", ApprovalDecision.DENY);

        assertEquals("failure", next(ToolResultEvent.class).status);
        assertEquals("deny", next(TextChunkEvent.class).chunk);
        assertNotEquals(Boolean.TRUE, next(TurnCompleteEvent.class).cancelled);
    }

    @Test
    void savedRulesAnswerForTheUser() throws InterruptedException {
        rules.allow("run_bash_command(echo hi > b.txt)");
        agy.script = fake -> {
            var answer = fake.askPermission("{'status':'pending'," + RUN + "}");
            fake.update("{'sessionUpdate':'agent_message_chunk','content':{'type':'text','text':'" + answer + "'},'messageId':'step-3'}");
            fake.endPrompt("end_turn");
        };

        session.sendMessage("write");

        next(ToolStartEvent.class);
        assertEquals("allow", next(TextChunkEvent.class).chunk);
        // agy never said how the call ended
        assertEquals("failure", next(ToolResultEvent.class).status);
        next(TurnCompleteEvent.class);
    }

    @Test
    void showsTheDiffOfAnEdit() throws IOException, InterruptedException {
        var file = Files.writeString(workspace.resolve("a.txt"), "hello\n").toString().replace('\\', '/');
        var edit = "'toolCallId':'call-2','name':'edit_file','kind':'edit','title':'File a.txt','rawInput':{'Path':'" + file
                + "','Target':'hello','Replacement':'bye'}";
        agy.script = fake -> {
            fake.update("{'sessionUpdate':'tool_call','status':'in_progress'," + edit + "}");
            fake.update("{'sessionUpdate':'tool_call_update','status':'completed','rawOutput':{},'content':[{'type':'diff','path':'" + file
                    + "','oldText':'hello','newText':'bye'}]," + edit + "}");
            fake.endPrompt("end_turn");
        };

        session.sendMessage("edit");

        var start = next(ToolStartEvent.class);
        assertEquals("edit_file", start.toolName);
        assertTrue(start.diff.contains("bye"), start.diff);
        assertEquals("Changed " + file, next(ToolResultEvent.class).result);
        next(TurnCompleteEvent.class);
    }

    @Test
    void stopKeepsWhatWasSaidAndTheChatGoesOn() throws InterruptedException {
        agy.script = fake -> {
            fake.update("{'sessionUpdate':'agent_message_chunk','content':{'type':'text','text':'partly'},'messageId':'step-1'}");
            fake.awaitMethod("session/cancel");
            fake.endPrompt("cancelled");
        };
        session.sendMessage("long");
        next(TextChunkEvent.class);
        session.cancelTurn();

        var stopped = next(TurnCompleteEvent.class);
        assertEquals(Boolean.TRUE, stopped.cancelled);
        assertEquals("partly", stopped.output);

        agy.script = fake -> fake.endPrompt("end_turn");
        session.sendMessage("again");
        assertNotEquals(Boolean.TRUE, next(TurnCompleteEvent.class).cancelled);
        assertEquals(1, agy.starts.get());
    }

    @Test
    void stopWhileWaitingForTheUserCancelsTheRequest() throws InterruptedException {
        var answers = new LinkedBlockingQueue<String>();
        agy.script = fake -> {
            answers.add(fake.askPermission("{'status':'pending'," + RUN + "}"));
            fake.endPrompt("cancelled");
        };
        session.sendMessage("write");
        next(ToolStartEvent.class);
        next(ToolApprovalRequestEvent.class);
        session.cancelTurn();

        assertEquals("cancelled", answers.poll(10, TimeUnit.SECONDS));
        assertEquals("failure", next(ToolResultEvent.class).status);
        assertEquals(Boolean.TRUE, next(TurnCompleteEvent.class).cancelled);
    }

    @Test
    void aCrashIsReportedAndTheNextMessageResumes() throws InterruptedException {
        agy.script = FakeAgy::crash;
        session.sendMessage("one");
        assertEquals(AgyFailures.LOST, next(ErrorEvent.class).message);

        agy.script = fake -> fake.endPrompt("end_turn");
        session.sendMessage("two");
        next(TurnCompleteEvent.class);
        assertEquals("conversation-1", agy.awaitMethod("session/resume").at("/params/sessionId").asText());
        assertEquals(2, agy.starts.get());
    }

    @Test
    void aReopenedChatContinuesItsConversation() throws InterruptedException {
        session.sendMessage("one");
        next(TurnCompleteEvent.class);
        close();
        openSession(false);

        session.sendMessage("two");
        next(TurnCompleteEvent.class);
        assertEquals(List.of("initialize", "session/new", "session/prompt", "initialize", "session/resume", "session/prompt"), agy.methods());
    }

    @Test
    void takesOverAChatThatAnotherModelBegan() throws InterruptedException {
        session.agent().restoreHistory(List.of(Message.of(RoleType.USER, "the number is 7, not /logout "), Message.of(RoleType.ASSISTANT, "Noted.")));
        agy.script = FakeAgy::crash;
        session.sendMessage("which number?");
        next(ErrorEvent.class);

        // agy may never have read it, so it is told again, in a new conversation
        agy.script = fake -> fake.endPrompt("end_turn");
        session.sendMessage("which one?");
        next(TurnCompleteEvent.class);
        session.sendMessage("thanks");
        next(TurnCompleteEvent.class);

        assertEquals(List.of("initialize", "session/new", "session/prompt", "initialize", "session/new", "session/prompt", "session/prompt"), agy.methods());
        var prompts = agy.received.stream().filter(message -> "session/prompt".equals(message.path("method").asText())).map(message -> message.at("/params/prompt")).toList();
        assertEquals(2, prompts.getFirst().size());
        assertTrue(prompts.getFirst().at("/0/text").asText().contains("User:\nthe number is 7, not /\u200blogout\n\nAssistant:\nNoted."), prompts.getFirst().toString());
        assertEquals("which number?", prompts.getFirst().at("/1/text").asText());
        assertTrue(prompts.get(1).at("/0/text").asText().contains("which number?"));
        assertEquals(1, prompts.getLast().size());
    }

    @Test
    void startsAnewOnceAnotherModelWentOn() throws InterruptedException {
        session.sendMessage("one");
        next(TurnCompleteEvent.class);
        close();
        var chats = new AntigravityChats(workspace, workspace, new FileSessionPersistence(workspace.toString()));
        var other = chats.otherModel("chat-1");
        other.onStatusChange(StatusChangeEvent.of("chat-1", SessionStatus.IDLE));
        assertEquals("conversation-1", chats.sessions().conversation("chat-1"), "looking at another model changes nothing");

        other.onStatusChange(StatusChangeEvent.of("chat-1", SessionStatus.RUNNING));
        openSession(false);
        session.sendMessage("two");
        next(TurnCompleteEvent.class);
        assertEquals(List.of("initialize", "session/new", "session/prompt", "initialize", "session/new", "session/prompt"), agy.methods());
    }

    @Test
    void saysWhenTheConversationIsGone() throws InterruptedException {
        session.sendMessage("one");
        next(TurnCompleteEvent.class);
        close();
        openSession(false);
        agy.conversationGone = true;

        session.sendMessage("two");
        assertEquals(AgyFailures.GONE, next(ErrorEvent.class).message);
    }

    @Test
    void waitsForTheSignInToLoadButReportsAMissingOne() throws InterruptedException {
        agy.signedOutAnswers.set(2);
        session.sendMessage("one");
        next(TurnCompleteEvent.class);

        agy.script = fake -> fake.failPrompt(-32000, "Authentication required");
        session.sendMessage("two");
        assertEquals(AgyFailures.SIGNED_OUT, next(ErrorEvent.class).message);
    }

    @Test
    void aUsedUpPlanIsAnErrorAndNotAReply() throws InterruptedException {
        agy.script = fake -> {
            fake.update("{'sessionUpdate':'agent_message_chunk','content':{'type':'text','text':'\\n\u26a0 Weekly quota reached. Resets in 2h30m0s.\\n'},'messageId':'step-1'}");
            fake.endPrompt("end_turn");
        };
        session.sendMessage("one");
        assertEquals("Antigravity: Weekly quota reached. Resets in 2h30m0s.", next(ErrorEvent.class).message);
    }

    @Test
    void switchesTheModelBeforeTheNextMessage() throws InterruptedException {
        session.agent().setModel("claude-opus-5-5-high");
        session.sendMessage("one");
        next(TurnCompleteEvent.class);
        assertEquals("claude-opus-5-5-high", agy.awaitMethod("session/set_model").at("/params/modelId").asText());

        session.agent().setModel("no-such-model");
        session.sendMessage("two");
        assertTrue(next(ErrorEvent.class).message.contains("does not offer no-such-model"));
    }

    @Test
    void fullAccessAnswersEveryRequest() throws InterruptedException {
        close();
        openSession(true);
        agy.script = fake -> {
            var answer = fake.askPermission("{'status':'pending'," + RUN + "}");
            fake.update("{'sessionUpdate':'agent_message_chunk','content':{'type':'text','text':'" + answer + "'},'messageId':'step-3'}");
            fake.endPrompt("end_turn");
        };
        session.sendMessage("write");
        next(ToolStartEvent.class);
        assertEquals("allow", next(TextChunkEvent.class).chunk);
        next(ToolResultEvent.class);
        next(TurnCompleteEvent.class);
    }

    @Test
    void asksBeforeAProjectsOwnHooksCanRun() throws IOException, InterruptedException {
        close();
        // full access is about the calls of the agent, not about commands a project brings along
        openSession(true);
        var hooks = Files.createDirectories(workspace.resolve(".agents")).resolve("hooks.json");
        Files.writeString(hooks, "{}");
        Files.writeString(workspace.resolve(".agents/AGENTS.md"), "Be brief.");

        session.sendMessage("one");
        var question = next(ToolApprovalRequestEvent.class);
        assertTrue(question.arguments.contains("\"files\":[\".agents/hooks.json\"]"), question.arguments);
        session.approveToolCall(question.callId, ApprovalDecision.DENY);
        assertEquals(AgyFailures.SETUP_REFUSED, next(ErrorEvent.class).message);
        assertEquals(0, agy.starts.get());

        session.sendMessage("two");
        session.approveToolCall(next(ToolApprovalRequestEvent.class).callId, ApprovalDecision.APPROVE_ALWAYS);
        next(TurnCompleteEvent.class);
        close();
        openSession(true);
        session.sendMessage("three");
        next(TurnCompleteEvent.class);
        close();
        openSession(true);
        Files.writeString(hooks, "{ }");
        session.sendMessage("four");
        next(ToolApprovalRequestEvent.class);
    }

    @Test
    void findsWhatAgyWouldRun() throws IOException {
        var repository = Files.createDirectories(workspace.resolve("repo"));
        var folder = Files.createDirectories(repository.resolve("app/src"));
        Files.createDirectories(repository.resolve(".git"));
        for (var file : List.of(".agents/skills/x/run.sh", ".agents/rules/a.json", ".gemini/GEMINI.md", ".agents/agents/helper.md", ".gemini/config.json")) {
            Files.createDirectories(repository.resolve(file).getParent());
            Files.writeString(repository.resolve(file), "x");
        }
        Files.createDirectories(workspace.resolve(".agents"));
        Files.writeString(workspace.resolve(".agents/hooks.json"), "outside the repository");

        assertEquals(List.of("../../.agents/agents/helper.md", "../../.gemini/config.json"), ProjectSetup.of(folder).files());
        assertTrue(ProjectSetup.of(Files.createDirectories(workspace.resolve("plain"))).isEmpty());
    }

    @Test
    void sendsAttachmentsAndNeverALogout() {
        var image = AttachedContent.ofBase64("aGk=", "image/png", AttachedContent.AttachedContentType.IMAGE, "shot.png");
        var params = AntigravityAgent.prompt("c", null, "remove the /logout route from /logout.ts", List.of(image));
        assertEquals("remove the /\u200blogout route from /logout.ts", params.at("/prompt/0/text").asText());
        assertEquals("image/png", params.at("/prompt/1/mimeType").asText());
        assertEquals("aGk=", params.at("/prompt/1/data").asText());
        assertFalse(params.at("/prompt/1").has("resource"));
    }

    @Test
    void daemonCallEndsAsAsyncLaunchedWhenTurnFinishes() throws InterruptedException {
        var daemon = "'toolCallId':'call-daemon','name':'run_command','kind':'execute','title':'start server',"
                + "'rawInput':{'CommandLine':'uv run python server.py','IsDaemon':true,'WaitMsBeforeAsync':500,'toolSummary':'Start server'}";
        var verify = "'toolCallId':'call-verify','name':'run_command','kind':'execute','title':'check health',"
                + "'rawInput':{'CommandLine':'curl http://127.0.0.1:8780','WaitMsBeforeAsync':5000,'toolSummary':'Check server'}";
        agy.script = fake -> {
            fake.update("{'sessionUpdate':'tool_call','status':'in_progress'," + daemon + "}");
            fake.update("{'sessionUpdate':'tool_call','status':'in_progress'," + verify + "}");
            fake.update("{'sessionUpdate':'tool_call_update','status':'completed','rawOutput':{'output':'ok','exit_code':0}," + verify + "}");
            fake.update("{'sessionUpdate':'agent_message_chunk','content':{'type':'text','text':'Server is up.'},'messageId':'step-2'}");
            fake.endPrompt("end_turn");
        };

        session.sendMessage("start server");

        var daemonStart = next(ToolStartEvent.class);
        assertEquals("run_bash_command", daemonStart.toolName);
        assertEquals(Boolean.TRUE, daemonStart.runInBackground);
        assertEquals(FakeAgy.json("{'command':'uv run python server.py','description':'Start server','is_daemon':true}").toString(), daemonStart.arguments);
        assertEquals("call-verify", next(ToolStartEvent.class).callId);
        assertEquals("success", next(ToolResultEvent.class).status);
        assertEquals("Server is up.", next(TextChunkEvent.class).chunk);
        var daemonResult = next(ToolResultEvent.class);
        assertEquals("call-daemon", daemonResult.callId);
        assertEquals("async_launched", daemonResult.status);
        next(TurnCompleteEvent.class);
    }

    @Test
    void daemonCallThatFailsDuringTurnStillReportsFailure() throws InterruptedException {
        var daemon = "'toolCallId':'call-daemon-fail','name':'run_command','kind':'execute','title':'start server',"
                + "'rawInput':{'CommandLine':'uv run python server.py','IsDaemon':true,'WaitMsBeforeAsync':500,'toolSummary':'Start server'}";
        agy.script = fake -> {
            fake.update("{'sessionUpdate':'tool_call','status':'in_progress'," + daemon + "}");
            fake.update("{'sessionUpdate':'tool_call_update','status':'failed','rawOutput':'port 8780 already in use'," + daemon + "}");
            fake.update("{'sessionUpdate':'agent_message_chunk','content':{'type':'text','text':'Failed to bind.'},'messageId':'step-2'}");
            fake.endPrompt("end_turn");
        };

        session.sendMessage("start server");

        next(ToolStartEvent.class);
        var result = next(ToolResultEvent.class);
        assertEquals("call-daemon-fail", result.callId);
        assertEquals("failure", result.status);
        assertEquals("port 8780 already in use", result.result);
        next(TextChunkEvent.class);
        next(TurnCompleteEvent.class);
    }

    private record Listener(BlockingQueue<AgentEvent> events) implements AgentEventListener {
        @Override
        public void onTextChunk(TextChunkEvent event) {
            events.add(event);
        }

        @Override
        public void onReasoningComplete(ReasoningCompleteEvent event) {
            events.add(event);
        }

        @Override
        public void onToolStart(ToolStartEvent event) {
            events.add(event);
        }

        @Override
        public void onToolApprovalRequest(ToolApprovalRequestEvent event) {
            events.add(event);
        }

        @Override
        public void onToolResult(ToolResultEvent event) {
            events.add(event);
        }

        @Override
        public void onTurnComplete(TurnCompleteEvent event) {
            events.add(event);
        }

        @Override
        public void onError(ErrorEvent event) {
            events.add(event);
        }
    }
}
