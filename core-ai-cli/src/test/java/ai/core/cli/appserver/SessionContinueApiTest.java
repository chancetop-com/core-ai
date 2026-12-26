package ai.core.cli.appserver;

import ai.core.agent.Agent;
import ai.core.agent.ExecutionContext;
import ai.core.api.server.session.SessionStatus;
import ai.core.api.server.session.StatusChangeEvent;
import ai.core.api.server.session.TurnCompleteEvent;
import ai.core.llm.LLMProvider;
import ai.core.llm.LLMProviderConfig;
import ai.core.llm.domain.CaptionImageRequest;
import ai.core.llm.domain.CaptionImageResponse;
import ai.core.llm.domain.Choice;
import ai.core.llm.domain.CompletionRequest;
import ai.core.llm.domain.CompletionResponse;
import ai.core.llm.domain.EmbeddingRequest;
import ai.core.llm.domain.EmbeddingResponse;
import ai.core.llm.domain.FinishReason;
import ai.core.llm.domain.FunctionCall;
import ai.core.llm.domain.Message;
import ai.core.llm.domain.RerankingRequest;
import ai.core.llm.domain.RerankingResponse;
import ai.core.llm.domain.RoleType;
import ai.core.llm.domain.Usage;
import ai.core.llm.streaming.StreamingCallback;
import ai.core.session.FileSessionPersistence;
import ai.core.session.InProcessAgentSession;
import ai.core.session.SessionLoad;
import ai.core.session.SessionLoads;
import ai.core.session.TurnPersistence;
import ai.core.session.context.SessionContextTurn;
import ai.core.session.transcript.CommittedContextLog;
import ai.core.session.transcript.InterruptedTurnRecovery;
import ai.core.session.transcript.LlmContextLogRecorder;
import ai.core.session.transcript.LlmContextLogStore;
import ai.core.session.transcript.LocalSessionForker;
import ai.core.session.transcript.SessionSnapshotReader;
import ai.core.session.transcript.TranscriptKinds;
import ai.core.session.transcript.TranscriptMetadata;
import ai.core.session.transcript.TranscriptRecorder;
import ai.core.session.transcript.TranscriptStore;
import ai.core.tool.ToolCall;
import ai.core.tool.ToolCallResult;
import com.fasterxml.jackson.databind.node.ObjectNode;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.LoggerFactory;

import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Cuts a session off the way an engine stop does, opens it again from the files and continues it.
 *
 * @author xander
 */
class SessionContinueApiTest {
    private static final String ID = "cli-continue";

    private static CompletionResponse text(String text) {
        return CompletionResponse.of(List.of(Choice.of(FinishReason.STOP, Message.of(RoleType.ASSISTANT, text))), new Usage(1, 1, 2));
    }

    private static CompletionResponse call(String id, String tool) {
        return CompletionResponse.of(List.of(Choice.of(FinishReason.TOOL_CALLS, Message.of(RoleType.ASSISTANT, "using " + tool, null, null,
                List.of(FunctionCall.of(id, "function", tool, "{\"target\":\"" + id + "\"}"))))), new Usage(1, 1, 2));
    }

    @SuppressWarnings("BusyWait")
    private static void await(BooleanSupplier condition, String what) throws InterruptedException {
        var deadline = System.currentTimeMillis() + 30_000;
        while (!condition.getAsBoolean()) {
            if (System.currentTimeMillis() > deadline) throw new AssertionError("timed out waiting for " + what);
            Thread.sleep(10);
        }
    }

    @SuppressFBWarnings("RFI_SET_ACCESSIBLE")
    private static void setField(Class<?> owner, Object target, String name, Object value) throws Exception {
        Field field = owner.getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }

    @TempDir
    Path dir;

    private ScriptedProvider provider;
    private final Set<String> toolCalls = ConcurrentHashMap.newKeySet();
    private final List<EngineSession> opened = new ArrayList<>();
    private EngineSession session;
    private SessionRunApi runApi;
    private SessionContinueApi api;

    @BeforeEach
    void setUp() throws Exception {
        var bootstrap = mock(EngineBootstrap.class);
        var registry = mock(EngineSessionRegistry.class);
        setField(EngineBootstrap.class, bootstrap, "workspace", dir);
        setField(EngineSessionRegistry.class, registry, "intake", new EngineQuiesce());
        when(registry.requireSession(any())).thenAnswer(ignored -> session);
        runApi = new SessionRunApi(bootstrap, registry);
        api = new SessionContinueApi(bootstrap, registry);
        session = open(false);
    }

    @AfterEach
    void tearDown() {
        opened.forEach(each -> each.inProcess().interruptForClose());
        opened.forEach(each -> each.inProcess().awaitTurnEnd(5_000));
        opened.forEach(EngineSession::close);
    }

    /** Wires a session from the files the way EngineSessionRegistry.build does. */
    private EngineSession open(boolean load) {
        return open(ID, load);
    }

    private EngineSession open(String id, boolean load) {
        // a killed engine's turn thread lives on in this process; it must not take the next engine's answers
        provider = new ScriptedProvider();
        var persistence = new FileSessionPersistence(dir.toString());
        var agent = Agent.builder().name("test").llmProvider(provider).persistenceProvider(persistence).systemPrompt("system")
                .toolCalls(List.of(new StubTool("quick", false, toolCalls), new StubTool("slow", true, toolCalls))).maxTurn(20).build();
        agent.setExecutionContext(ExecutionContext.builder().sessionId(id).build());
        if (load) {
            agent.restore(id, ((SessionLoad.Ok) SessionLoads.load(persistence, id)).domain());
        }
        var recovered = load && InterruptedTurnRecovery.recover(dir, id, agent);
        var recorder = new TranscriptRecorder(TranscriptStore.open(dir, id), new TranscriptMetadata("ws", "test", "cli", () -> "m", null),
                () -> agent.getMessages().size(), null);
        recorder.sessionStart(agent.getMessages(), load ? CommittedContextLog.read(dir, id) : CommittedContextLog.NONE);
        var inProcess = new InProcessAgentSession(id, agent, true, null, false, recorder);
        inProcess.onEvent(recorder);
        var result = new EngineSession(id, agent, inProcess, null, recorder);
        result.setLlmContextLogRecorder(LlmContextLogRecorder.attach(dir, id, inProcess, recorder, load));
        result.setLifecycle(new SessionLifecycleSource(id, inProcess, dir, () -> null));
        if (recovered) result.save();
        opened.add(result);
        return result;
    }

    private void send(String text) {
        var params = params().put("turnId", "turn-" + text);
        params.putArray("parts").addObject().put("type", "text").put("text", text);
        runApi.send(params);
    }

    private void runTurn(String text, String answer) throws InterruptedException {
        provider.responses.add(text(answer));
        send(text);
        await(() -> !session.inProcess().hasPendingWork() && session.inProcess().taskRuns().activeSnapshot() == null, "turn " + text);
    }

    /** Idle alone is not enough: a batch the driver has just taken is neither queued nor running yet. */
    private void awaitContinued() throws InterruptedException {
        await(() -> !session.inProcess().hasPendingWork() && session.inProcess().taskRuns().activeSnapshot() == null, "the continued turn");
    }

    private void stopEngine() {
        session.inProcess().interruptForClose();
        assertTrue(session.inProcess().awaitTurnEnd(5_000), "the turn should unwind");
        session.save();
        session.close();
    }

    private ObjectNode params() {
        return Params.object().put("sessionId", ID);
    }

    private String lastRequest() {
        var builder = new StringBuilder();
        for (var message : provider.requests.getLast()) {
            builder.append(message.role).append(": ").append(message.getJoinedTextContent());
            if (message.toolCalls != null) message.toolCalls.forEach(call -> builder.append(" call=").append(call.id));
            builder.append('\n');
        }
        return builder.toString();
    }

    private void assertToolCallsAnswered() {
        var answered = provider.requests.getLast().stream().filter(message -> message.toolCallId != null).map(message -> message.toolCallId).toList();
        provider.requests.getLast().stream().filter(message -> message.toolCalls != null).flatMap(message -> message.toolCalls.stream())
                .forEach(call -> assertTrue(answered.contains(call.id), "unanswered tool call " + call.id));
    }

    private void stopTurn(String text) throws InterruptedException {
        send(text);
        await(provider.waiting::get, "the model call");
        session.inProcess().cancelTurn();
        awaitContinued();
    }

    /** A turn an editor runs in the same session: it lands in the snapshot and the context log, but in no transcript. */
    private void editorTurn(String question, String answer) {
        var persistence = new FileSessionPersistence(dir.toString());
        var editor = new ScriptedProvider();
        editor.responses.add(text(answer));
        var agent = Agent.builder().name("test").llmProvider(editor).persistenceProvider(persistence).systemPrompt("system").build();
        agent.setExecutionContext(ExecutionContext.builder().sessionId(ID).build());
        if (SessionLoads.load(persistence, ID) instanceof SessionLoad.Ok ok) agent.restore(ID, ok.domain());
        try (var recorder = LlmContextLogRecorder.attachToAgent(dir, ID, agent, null, true)) {
            recorder.onStatusChange(StatusChangeEvent.of(ID, SessionStatus.RUNNING));
            agent.run(question);
            recorder.onTurnComplete(TurnCompleteEvent.of(ID, answer));
        }
        TurnPersistence.save(agent, ID, LoggerFactory.getLogger(SessionContinueApiTest.class), "editor turn");
    }

    /** What the chat shows: the request of every visible turn. */
    private List<String> chat(EngineSession shown) {
        return shown.visibleRecords().stream().filter(record -> TranscriptKinds.TURN_START.equals(record.kind))
                .map(record -> String.valueOf(record.objects("inputs").getFirst().get("text")).lines().findFirst().orElse("")).toList();
    }

    /** What the model will see of the user's side. */
    private List<String> asked(EngineSession shown) {
        return shown.agent().getMessages().stream().filter(message -> message.role == RoleType.USER).map(Message::getTextContent).toList();
    }

    @Test
    void showsATurnAnEditorRanAndKeepsShowingIt() throws InterruptedException {
        runTurn("first", "answer");
        stopTurn("stopped");
        stopEngine();
        editorTurn("from the editor", "edited");
        for (int i = 0; i < 3; i++) {
            session = open(true);
            assertEquals(List.of("first", "stopped", "from the editor"), chat(session));
            var asked = asked(session);
            assertEquals("from the editor", asked.getLast());
            assertEquals(asked.stream().distinct().toList(), asked);
            stopEngine();
        }
        session = open(true);
        runTurn("third", "answer");
        stopEngine();
        session = open(true);
        assertEquals(List.of("first", "stopped", "from the editor", "third"), chat(session));
    }

    @Test
    void aForkShowsTheEditorTurnItEndsWith() throws InterruptedException {
        runTurn("first", "answer");
        stopEngine();
        editorTurn("from the editor", "edited");
        editorTurn("again from the editor", "edited");
        var turns = SessionSnapshotReader.readLlmLog(dir, ID).turns();
        LocalSessionForker.fork(dir, ID, "cli-fork-1", turns.get(1).turnSeq());
        LocalSessionForker.fork(dir, ID, "cli-fork-2", null);
        assertEquals(List.of("first", "from the editor"), chat(open("cli-fork-1", true)));
        assertEquals(List.of("first", "from the editor", "again from the editor"), chat(open("cli-fork-2", true)));
        // opening the source settles the log; a fork from the middle must still know what its transcript lacks
        session = open(true);
        turns = SessionSnapshotReader.readLlmLog(dir, ID).turns();
        LocalSessionForker.fork(dir, ID, "cli-fork-3", turns.get(1).turnSeq());
        assertEquals(List.of("first", "from the editor"), chat(open("cli-fork-3", true)));
    }

    @Test
    void undoingAStoppedTurnLeavesTheFinishedOnesAlone() throws InterruptedException {
        runTurn("first", "answer");
        runTurn("second", "answer");
        send("stop me");
        await(provider.waiting::get, "the model call");
        session.inProcess().cancelTurn();
        await(() -> !session.inProcess().hasPendingWork() && session.inProcess().taskRuns().activeSnapshot() == null, "the stop");
        session.undo();
        assertEquals(List.of("first", "second"), chat(session));
        assertEquals(List.of("first", "second"), asked(session));
        session.undo();
        assertEquals(List.of("first"), chat(session));
        assertEquals(List.of("first"), asked(session));
    }

    @Test
    void undoingAnEditorTurnLeavesTheRestAlone() throws InterruptedException {
        runTurn("first", "answer");
        stopEngine();
        editorTurn("from the editor", "edited");
        session = open(true);
        session.undo();
        stopEngine();
        session = open(true);
        assertEquals(List.of("first"), asked(session));
        assertEquals(List.of("first"), chat(session));
        assertEquals(2, SessionSnapshotReader.readLlmLog(dir, ID).turns().size(), "nothing was copied into the log again");
    }

    @Test
    void aStoppedTurnBetweenEditorTurnsShowsOnce() throws InterruptedException {
        runTurn("first", "answer");
        stopEngine();
        editorTurn("editor one", "edited");
        session = open(true);
        stopTurn("stopped");
        stopEngine();
        editorTurn("editor two", "edited");
        for (int i = 0; i < 2; i++) {
            session = open(true);
            assertEquals(List.of("first", "editor one", "stopped", "editor two"), chat(session));
            stopEngine();
        }
    }

    @Test
    void aStoppedTurnDoesNotHideTheNextTurnOfASessionAnEditorCreated() throws InterruptedException {
        stopEngine();
        editorTurn("editor one", "edited");
        session = open(true);
        stopTurn("stopped");
        stopEngine();
        editorTurn("editor two", "edited");
        session = open(true);
        assertEquals(List.of("editor one", "stopped", "editor two"), chat(session));
    }

    /** A log whose only turns come from before it existed: none of them says where it ends in the transcript. */
    @Test
    void aForkOfABaselineThatNamesNoTranscriptPositionKeepsItsLastTurn() throws Exception {
        runTurn("first", "answer");
        runTurn("second", "answer");
        stopEngine();
        var log = dir.resolve(ID + ".llm.jsonl");
        Files.writeString(log, Files.readString(log).replaceAll(",?\"event_seq\":\\d+", "").replace("\"kind\":\"turn_commit\"", "\"kind\":\"turn_commit\",\"legacy_baseline\":true"));
        assertTrue(SessionSnapshotReader.readLlmLog(dir, ID).turns().stream().allMatch(SessionContextTurn::legacyBaseline));
        LocalSessionForker.fork(dir, ID, "cli-fork-1", null);
        assertEquals(List.of("first", "second"), chat(open("cli-fork-1", true)));
    }

    @Test
    void aForkOfASessionFromBeforeTheContextLogKeepsItsLastTurn() throws Exception {
        runTurn("first", "answer");
        runTurn("second", "answer");
        stopEngine();
        LlmContextLogStore.delete(dir, ID);
        LocalSessionForker.fork(dir, ID, "cli-fork-1", null);
        for (int i = 0; i < 2; i++) {
            var fork = open("cli-fork-1", true);
            assertEquals(List.of("first", "second"), chat(fork));
            assertEquals(List.of("first", "second"), asked(fork));
            fork.close();
        }
    }

    @Test
    void aForkOfASessionFromBeforeTheContextLogLeavesOutWhatWasUndone() throws Exception {
        runTurn("first", "answer");
        runTurn("undone", "answer");
        session.undo();
        runTurn("third", "answer");
        stopEngine();
        LlmContextLogStore.delete(dir, ID);
        LocalSessionForker.fork(dir, ID, "cli-fork-1", null);
        for (int i = 0; i < 2; i++) {
            var fork = open("cli-fork-1", true);
            assertEquals(List.of("first", "third"), chat(fork));
            assertEquals(List.of("first", "third"), asked(fork));
            fork.close();
        }
    }

    /** Its first turns were never written down: they are cut out of the context by position at every open. */
    @Test
    void aForkOfASessionWithoutATranscriptOfItsStartShowsEveryTurnOnce() throws Exception {
        stopEngine();
        TranscriptStore.delete(dir, ID);
        LlmContextLogStore.delete(dir, ID);
        Files.deleteIfExists(dir.resolve(ID + ".data"));
        editorTurn("editor one", "edited");
        session = open(true);
        runTurn("second", "answer");
        stopEngine();
        LocalSessionForker.fork(dir, ID, "cli-fork-1", null);
        assertEquals(List.of("editor one", "second"), chat(open("cli-fork-1", true)));
    }

    @Test
    void anEditorTurnAfterAKilledFirstTurnIsTheNewestWork() throws InterruptedException {
        send("killed");
        await(provider.waiting::get, "the model call");
        var killed = session;
        editorTurn("from the editor", "edited");
        session = open(true);
        assertEquals(List.of("killed", "from the editor"), chat(session));
        assertFalse(session.openState().has("interruptedRun"));
        killed.inProcess().interruptForClose();
    }

    @Test
    void anEditorTurnSupersedesTheCutOffRun() throws InterruptedException {
        runTurn("first", "answer");
        send("cut off");
        await(provider.waiting::get, "the model call");
        stopEngine();
        editorTurn("never mind, do it like this", "finished in the editor");
        session = open(true);
        assertFalse(session.openState().has("interruptedRun"));
        assertEquals("superseded", api.continueRun(params()).path("reason").asText());
        assertEquals(List.of("first", "cut off", "never mind, do it like this"), chat(session));
    }

    @Test
    void keepsACutOffTurnOfASessionOlderThanTheContextLog() throws Exception {
        runTurn("first", "answer");
        runTurn("second", "answer");
        stopEngine();
        Files.delete(dir.resolve(ID + ".llm.jsonl"));
        session = open(true);
        stopTurn("stopped");
        send("cut off");
        await(provider.waiting::get, "the model call");
        session.save();
        var killed = new ArrayList<>(List.of(session));

        for (int i = 0; i < 3; i++) {
            session = open(true);
            assertEquals(List.of("first", "second", "stopped", "cut off"), chat(session));
            assertEquals(List.of("first", "second", "cut off"), asked(session));
            assertEquals(1, session.agent().getHistory().stream().filter(message -> "cut off".equals(message.getTextContent())).count());
            assertTrue(session.openState().has("interruptedRun"));
            killed.add(session);
        }
        assertEquals("continued", api.continueRun(params()).path("status").asText());
        killed.forEach(each -> each.inProcess().interruptForClose());
    }

    @Test
    void undoBehindAStoppedTurnTakesBothOutOfTheChat() throws InterruptedException {
        runTurn("first", "answer");
        runTurn("again", "answer");
        stopTurn("again");
        stopEngine();
        session = open(true);
        session.undo();
        assertEquals(List.of("first"), asked(session));
        assertEquals(List.of("first"), chat(session));
        stopEngine();
        session = open(true);
        assertEquals(List.of("first"), chat(session));
    }

    @Test
    void continuesATurnThatWasCutOffInsideATool() throws InterruptedException {
        runTurn("first question", "first answer");
        provider.responses.add(call("c-done", "quick"));
        provider.responses.add(call("c-cut", "slow"));
        send("second question");
        await(() -> toolCalls.contains("c-cut"), "the slow tool");
        stopEngine();

        session = open(true);
        assertTrue(session.openState().has("interruptedRun"));
        provider.responses.add(text("all done"));
        var result = api.continueRun(params());
        assertEquals("continued", result.path("status").asText());
        awaitContinued();

        var request = lastRequest();
        assertTrue(request.contains("first answer"), request);
        assertTrue(request.contains("second question"), request);
        assertTrue(request.contains("c-done"), request);
        assertTrue(request.contains(ContinuationPrompt.MARKER), request);
        assertTrue(request.contains("so its outcome is unknown"), request);
        assertToolCallsAnswered();
        assertEquals("skipped", api.continueRun(params()).path("status").asText());
        assertFalse(session.openState().has("interruptedRun"));
    }

    @Test
    void survivesAKillInTheVeryFirstTurn() throws InterruptedException {
        provider.responses.add(call("c-done", "quick"));
        provider.responses.add(call("c-killed", "slow"));
        send("only question");
        await(() -> toolCalls.contains("c-killed"), "the slow tool");

        // no save and no close: the files are what a killed process leaves behind
        var killed = session;
        session = open(true);
        provider.responses.add(text("recovered"));
        assertEquals("continued", api.continueRun(params()).path("status").asText());
        awaitContinued();
        var request = lastRequest();
        assertTrue(request.contains("only question"), request);
        assertTrue(request.contains("call=c-done"), request);
        assertTrue(request.contains("slow {\"target\":\"c-killed\"} -> outcome unknown"), request);
        assertToolCallsAnswered();
        killed.inProcess().interruptForClose();
    }

    @Test
    void aSecondKillStillLeavesTheTurnInPlace() throws InterruptedException {
        runTurn("first question", "first answer");
        provider.responses.add(call("c-1", "quick"));
        provider.responses.add(call("c-2", "slow"));
        send("second question");
        await(() -> toolCalls.contains("c-2"), "the slow tool");
        var killed = session;

        session = open(true);
        assertEquals("continued", api.continueRun(params()).path("status").asText());
        await(provider.waiting::get, "the continued turn");
        var killedAgain = session;

        session = open(true);
        var turns = SessionSnapshotReader.readTranscriptRecords(dir, ID);
        assertFalse(turns.stream().anyMatch(record -> TranscriptKinds.REWIND.equals(record.kind)), "nothing vanishes from the chat");
        assertEquals(3, turns.stream().filter(record -> TranscriptKinds.TURN_START.equals(record.kind)).count());
        provider.responses.add(text("done"));
        assertEquals("continued", api.continueRun(params()).path("status").asText());
        awaitContinued();
        assertTrue(lastRequest().contains("second question") && lastRequest().contains("call=c-1"), lastRequest());
        killed.inProcess().interruptForClose();
        killedAgain.inProcess().interruptForClose();
    }

    @Test
    void aStoppedTurnBeforeTheCutOffDoesNotConfuseUndo() throws InterruptedException {
        runTurn("first", "answer");
        send("stopped");
        await(provider.waiting::get, "the model call");
        session.inProcess().cancelTurn();
        awaitContinued();
        send("cut off");
        await(provider.waiting::get, "the model call");
        stopEngine();
        session = open(true);
        assertTrue(session.openState().has("interruptedRun"));
        session.undo();
        assertFalse(session.openState().has("interruptedRun"), "the user took it back");
    }

    @Test
    void deliversWhatTheUserSaidWhileTheTurnWasRunning() throws InterruptedException {
        send("question");
        await(provider.waiting::get, "the model call");
        send("use the other file instead");
        stopEngine();

        session = open(true);
        provider.responses.add(text("ok"));
        int before = provider.requests.size();
        api.continueRun(params());
        awaitContinued();
        assertEquals(before + 1, provider.requests.size(), "the very first model call must already see it");
        assertTrue(lastRequest().contains("use the other file instead"), lastRequest());
    }

    @Test
    void leavesAStoppedOrFinishedSessionAlone() throws InterruptedException {
        runTurn("finished", "answer");
        assertEquals("superseded", api.continueRun(params()).path("reason").asText());

        send("stopped");
        await(provider.waiting::get, "the model call");
        session.inProcess().cancelTurn();
        stopEngine();
        session = open(true);
        assertEquals("superseded", api.continueRun(params()).path("reason").asText());
        assertFalse(session.openState().has("interruptedRun"));
    }

    @Test
    void skipsARunTheClientHasNotSeenAndOneTheUserUndid() throws InterruptedException {
        send("question");
        await(provider.waiting::get, "the model call");
        stopEngine();
        session = open(true);
        assertEquals("superseded", api.continueRun(params().put("taskRunId", "run-other")).path("reason").asText());
        session.undo();
        assertEquals("superseded", api.continueRun(params()).path("reason").asText());
    }

    @Test
    void stopsAskingItselfAfterContinuationsThatGotNowhere() throws InterruptedException {
        send("question");
        await(provider.waiting::get, "the model call");
        for (int i = 0; i < 3; i++) {
            stopEngine();
            session = open(true);
            assertEquals("continued", api.continueRun(params()).path("status").asText());
            await(provider.waiting::get, "the model call");
        }
        stopEngine();
        session = open(true);
        assertEquals("attempt_limit", api.continueRun(params()).path("reason").asText());
        assertEquals("continued", api.continueRun(params().put("manual", true)).path("status").asText());
    }

    /** Runs until its turn is cancelled when slow, like a shell command that is still going. */
    private static final class StubTool extends ToolCall {
        private final Set<String> entered;
        private final boolean slow;

        StubTool(String name, boolean slow, Set<String> entered) {
            setName(name);
            setDescription(name);
            setParameters(List.of());
            this.slow = slow;
            this.entered = entered;
        }

        @Override
        public ToolCallResult execute(String arguments) {
            entered.add(arguments.replaceAll(".*:\"(.*)\"}", "$1"));
            if (!slow) return ToolCallResult.completed("quick result");
            try {
                Thread.sleep(60_000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return ToolCallResult.failed("interrupted");
        }
    }

    /** Answers from the script; with nothing scripted the call hangs until it is interrupted. */
    private static final class ScriptedProvider extends LLMProvider {
        private final BlockingQueue<CompletionResponse> responses = new LinkedBlockingQueue<>();
        private final List<List<Message>> requests = new CopyOnWriteArrayList<>();
        private final AtomicBoolean waiting = new AtomicBoolean();

        ScriptedProvider() {
            super(new LLMProviderConfig("mock-model", 0.7, "mock-embedding-model"));
        }

        @Override
        protected CompletionResponse doCompletion(CompletionRequest request) {
            requests.add(List.copyOf(request.messages));
            waiting.set(responses.isEmpty());
            try {
                return responses.take();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("cancelled", e);
            } finally {
                waiting.set(false);
            }
        }

        @Override
        protected CompletionResponse doCompletionStream(CompletionRequest request, StreamingCallback callback) {
            return doCompletion(request);
        }

        @Override
        public EmbeddingResponse embeddings(EmbeddingRequest request) {
            throw new UnsupportedOperationException();
        }

        @Override
        public RerankingResponse rerankings(RerankingRequest request) {
            throw new UnsupportedOperationException();
        }

        @Override
        public CaptionImageResponse captionImage(CaptionImageRequest request) {
            throw new UnsupportedOperationException();
        }

        @Override
        public String name() {
            return "scripted";
        }
    }
}
