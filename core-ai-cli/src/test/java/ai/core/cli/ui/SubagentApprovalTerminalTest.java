package ai.core.cli.ui;

import ai.core.agent.Agent;
import ai.core.api.server.session.AgentEventListener;
import ai.core.api.server.session.AgentSession;
import ai.core.api.server.session.ApprovalDecision;
import ai.core.api.server.session.TextChunkEvent;
import ai.core.api.server.session.ToolApprovalRequestEvent;
import ai.core.api.server.session.TurnCompleteEvent;
import ai.core.cli.listener.CliEventListener;
import ai.core.llm.domain.Usage;
import org.jline.terminal.impl.ExternalTerminal;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Plays a person at a scripted terminal while subagents ask for approval from their own threads: several at once,
 * during a turn, and while the input prompt is open.
 *
 * @author xander
 */
@Timeout(60)
class SubagentApprovalTerminalTest {
    private static final String SESSION = "test-session";
    private static final String DOWN = "\u001B[B";
    private static final String ENTER = "\r";
    private static final String LAST_OPTION = "No, and always deny";

    private final Map<String, ApprovalDecision> decisions = new ConcurrentHashMap<>();
    private final Map<String, Boolean> interrupted = new ConcurrentHashMap<>();
    private final ByteArrayOutputStream screen = new ByteArrayOutputStream();
    private final PipedOutputStream keyboard = new PipedOutputStream();
    private ExternalTerminal terminal;
    private TerminalUI ui;
    private CliEventListener renderer;
    private AgentEventListener listener;

    @BeforeEach
    void setUp() throws IOException {
        terminal = new ExternalTerminal("test", "xterm", new PipedInputStream(keyboard), screen, StandardCharsets.UTF_8);
        ui = new TerminalUI(terminal);
        var session = mock(AgentSession.class);
        doAnswer(call -> decisions.put(call.getArgument(0), call.getArgument(1))).when(session).approveToolCall(anyString(), any());
        var agent = mock(Agent.class);
        when(agent.getCurrentTokenUsage()).thenReturn(new Usage(0, 0, 0));
        renderer = new CliEventListener(ui, session, agent);
        listener = renderer.behindDialogs();
    }

    @AfterEach
    void tearDown() throws IOException {
        renderer.getPanel().stopSpinnerIfActive();
        terminal.close();
    }

    @Test
    void enterMeantForThePromptApprovesNothing() throws Exception {
        var input = CompletableFuture.supplyAsync(ui::readInput);
        await(() -> output().contains("❯"));
        type("hel");
        await(() -> output().contains("hel"));

        ask("call-1", "job A", "rm -rf build");
        await(() -> output().contains(LAST_OPTION));
        type("quick" + ENTER + ENTER);
        Thread.sleep(300);
        assertTrue(decisions.isEmpty(), "keys meant for the prompt answered the question: " + decisions);
        assertFalse(input.isDone(), "the prompt read keys while the question was open");

        type(DOWN + ENTER);
        await(() -> decisions.containsKey("call-1"));
        assertEquals(ApprovalDecision.APPROVE, decisions.get("call-1"));

        type("p" + ENTER);
        assertEquals("help", input.get());
    }

    @Test
    void parallelSubagentsAreAskedOneAtATime() throws Exception {
        ask("call-a", "job A", "echo a");
        await(() -> questions() == 1 && output().contains(LAST_OPTION));
        ask("call-b", "job B", "echo b");
        Thread.sleep(300);
        assertEquals(1, questions(), "the second question must wait for the first answer");
        assertTrue(output().contains("Subagent \"job A\" asks to run: Bash(echo a)"));

        type(DOWN + ENTER);
        await(() -> questions() == 2 && decisions.size() == 1);
        assertTrue(output().contains("Subagent \"job B\" asks to run: Bash(echo b)"));
        type(ENTER);
        Thread.sleep(300);
        assertEquals(1, decisions.size(), "a second Enter must not answer the next question");
        type(DOWN + DOWN + DOWN + ENTER);

        await(() -> decisions.size() == 2);
        assertEquals(Map.of("call-a", ApprovalDecision.APPROVE, "call-b", ApprovalDecision.DENY), decisions);
        await(() -> interrupted.size() == 2);
        assertEquals(Map.of("call-a", Boolean.FALSE, "call-b", Boolean.FALSE), interrupted, "a refusal must not look like a cancellation");
    }

    @Test
    void theRunningTurnWaitsWithItsOutputUntilTheQuestionIsAnswered() throws Exception {
        ask("call-1", "job A", "echo a");
        await(() -> output().contains(LAST_OPTION));

        listener.onTextChunk(TextChunkEvent.of(SESSION, "main answer\n"));
        listener.onTurnComplete(TurnCompleteEvent.of(SESSION, "main answer"));
        Thread.sleep(300);
        assertFalse(output().contains("main answer"), "turn output must not run into the open question");

        type(DOWN + ENTER);
        await(() -> decisions.containsKey("call-1"));
        assertTrue(output().contains("main answer"));
    }

    @Test
    void cancelledSubagentLeavesTheQueue() throws Exception {
        ask("call-a", "job A", "echo a");
        await(() -> output().contains(LAST_OPTION));
        var cancelled = ask("call-b", "job B", "echo b");
        await(() -> cancelled.getState() == Thread.State.WAITING);

        cancelled.interrupt();
        await(() -> decisions.containsKey("call-b"));
        assertEquals(ApprovalDecision.DENY, decisions.get("call-b"));
        await(() -> interrupted.containsKey("call-b"));
        assertTrue(interrupted.get("call-b"), "the cancelled run must learn that it was cancelled, not refused");

        type(DOWN + ENTER);
        await(() -> decisions.containsKey("call-a"));
        assertEquals(ApprovalDecision.APPROVE, decisions.get("call-a"));
        assertEquals(1, questions());
    }

    @Test
    void subagentCancelledWhileItsQuestionIsOpenFreesTheKeyboard() throws Exception {
        var cancelled = ask("call-a", "job A", "echo a");
        await(() -> output().contains(LAST_OPTION));
        ask("call-b", "job B", "echo b");

        cancelled.interrupt();
        await(() -> decisions.containsKey("call-a") && questions() == 2);
        assertEquals(ApprovalDecision.DENY, decisions.get("call-a"));
        await(() -> interrupted.containsKey("call-a"));
        assertTrue(interrupted.get("call-a"), "the cancelled run must learn that it was cancelled, not refused");
        Thread.sleep(300);
        type(DOWN + ENTER);
        await(() -> decisions.containsKey("call-b"));
        assertEquals(ApprovalDecision.APPROVE, decisions.get("call-b"));
    }

    @Test
    void subagentCancelledWhileItsQuestionOpensIsNeverAsked() throws Exception {
        ui.dialogs().onDialog(() -> Thread.currentThread().interrupt(), () -> { });

        ask("call-1", "job A", "rm -rf build");
        await(() -> decisions.containsKey("call-1"));

        assertEquals(ApprovalDecision.DENY, decisions.get("call-1"));
        assertEquals(0, questions());
        await(() -> interrupted.containsKey("call-1"));
        assertTrue(interrupted.get("call-1"));
    }

    @Test
    void pasteUnderWayIsCompleteBeforeTheQuestionIsShown() throws Exception {
        var input = CompletableFuture.supplyAsync(ui::readInput);
        await(() -> output().contains("❯"));
        type("\u001B[200~line one\nline two");
        Thread.sleep(50);
        ask("call-1", "job A", "echo a");
        Thread.sleep(50);
        type("\nline three\u001B[201~");

        await(() -> output().contains(LAST_OPTION));
        assertFalse(input.isDone(), "a part of the paste was submitted");
        type(DOWN + ENTER);
        await(() -> decisions.containsKey("call-1"));
        type(ENTER);
        assertEquals("line one\nline two\nline three", input.get());
    }

    @Test
    void theOwnAgentIsStillAnsweredWithEnter() throws Exception {
        ask("call-1", null, "echo main");
        await(() -> output().contains(LAST_OPTION));
        type(ENTER);
        await(() -> decisions.containsKey("call-1"));

        assertEquals(ApprovalDecision.APPROVE, decisions.get("call-1"));
        assertEquals(0, questions());
    }

    private Thread ask(String callId, String taskName, String command) {
        var event = ToolApprovalRequestEvent.of(SESSION, callId, "run_bash_command", "{\"command\":\"" + command + "\"}",
                "run_bash_command(" + command + ")");
        event.taskName = taskName;
        event.taskId = taskName == null ? null : "sa-" + callId;
        return Thread.ofVirtual().start(() -> {
            listener.onToolApprovalRequest(event);
            interrupted.put(callId, Thread.interrupted());
        });
    }

    private int questions() {
        return output().split("asks to run", -1).length - 1;
    }

    private String output() {
        return screen.toString(StandardCharsets.UTF_8);
    }

    private void type(String keys) throws IOException {
        keyboard.write(keys.getBytes(StandardCharsets.UTF_8));
        keyboard.flush();
    }

    private void await(BooleanSupplier condition) throws InterruptedException {
        for (int i = 0; i < 500; i++) {
            if (condition.getAsBoolean()) return;
            Thread.sleep(20);
        }
        throw new AssertionError("condition not met, screen:\n" + output() + "\ndecisions: " + decisions);
    }
}
