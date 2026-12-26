package ai.core.cli.acp;

import ai.core.api.server.session.ApprovalDecision;
import ai.core.session.transcript.TranscriptKinds;
import ai.core.utils.JsonUtil;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mockito;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static ai.core.cli.acp.EditorSessions.asked;
import static ai.core.cli.acp.EditorSessions.call;
import static ai.core.cli.acp.EditorSessions.failure;
import static ai.core.cli.acp.EditorSessions.ofKind;
import static ai.core.cli.acp.EditorSessions.questions;
import static ai.core.cli.acp.EditorSessions.text;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * What an editor session leaves for the chat in the desktop and the terminal.
 *
 * @author xander
 */
class AcpSessionRecorderTest {
    private static final String ID = "acp-test";

    @TempDir
    Path dir;
    @TempDir
    Path killed;

    private EditorSessions editors;

    @BeforeEach
    void createEditors() {
        editors = new EditorSessions(dir);
    }

    @Test
    void recordsWhatTheChatShows() {
        var session = editors.create(ID);
        editors.prompt(session, "first", call("call-1"), text("found it"));
        editors.prompt(session, "second", text("answer"));
        session.recorder().close();

        var records = editors.shown(ID);
        assertEquals(List.of("first", "second"), questions(records));
        assertEquals("mock-model", ofKind(records, TranscriptKinds.TURN_START).getFirst().text("model"));
        assertEquals("mcp", ofKind(records, TranscriptKinds.TOOL_START).getFirst().text("toolType"));
        assertEquals(1, ofKind(records, TranscriptKinds.TOOL_RESULT).size());
        var first = ofKind(records, TranscriptKinds.TURN_COMPLETE).getFirst();
        assertEquals(20L, first.number("input_tokens"));
        assertTrue(first.text("output").endsWith("found it"));
        assertTrue(records.stream().allMatch(record -> record.seq > 0), "nothing has to be guessed from the snapshot");
    }

    @Test
    void recordsHowLongTheUserWaitedForTheModel() {
        var session = editors.create(ID);
        editors.prompt(session, "slow", () -> {
            pause(30);
            return text("answer").get();
        });
        session.recorder().close();

        assertTrue(ofKind(editors.shown(ID), TranscriptKinds.TURN_COMPLETE).getFirst().number("waiting_ms") >= 30);
    }

    @Test
    void newSessionLeavesNoRecordsBeforeItsFirstPrompt() throws IOException {
        editors.create(ID).recorder().close();

        try (var files = Files.list(dir)) {
            assertEquals(List.of(), files.map(Path::toString).toList());
        }
    }

    @Test
    void undoneTurnLeavesTheChatAndTheUsage() {
        var session = editors.create(ID);
        editors.prompt(session, "keep", text("a"));
        editors.prompt(session, "take back", text("b"));
        assertTrue(editors.command(session, "/undo").startsWith("Undone"));
        assertEquals(10, session.agent().getCurrentTokenUsage().getPromptTokens());
        editors.prompt(session, "instead", text("c"));
        session.recorder().close();

        assertEquals(List.of("keep", "instead"), questions(editors.shown(ID)));
        assertEquals(List.of("keep", "instead"), asked(editors.load(ID).agent()));
    }

    @Test
    void undoAfterCompactionTakesBackOnlyTheLastTurn() {
        var session = editors.create(ID);
        for (var i = 1; i <= 4; i++) editors.prompt(session, "question " + i, text("answer " + i));
        var compacted = editors.command(session, "/compact", text("summary of the earlier turns"));
        assertTrue(compacted.startsWith("Compacted"), compacted);
        editors.prompt(session, "question 5", text("answer 5"));
        assertTrue(editors.command(session, "/undo").startsWith("Undone"));
        editors.prompt(session, "question 6", text("answer 6"));
        session.recorder().close();

        var records = editors.shown(ID);
        assertEquals(List.of("question 1", "question 2", "question 3", "question 4", "question 6"), questions(records));
        assertEquals(1, ofKind(records, TranscriptKinds.COMPRESSION).stream().filter(record -> Boolean.TRUE.equals(record.bool("completed"))).count());
    }

    @Test
    void contextLogKnowsWhereEachTurnEndsInTheChat() throws IOException {
        var session = editors.create(ID);
        editors.prompt(session, "first", text("a"));
        editors.prompt(session, "breaks", failure("provider said no"));
        editors.prompt(session, "last", text("b"));
        session.recorder().close();

        var ends = ofKind(editors.shown(ID), TranscriptKinds.TURN_COMPLETE).stream().map(record -> record.seq).toList();
        var committed = new ArrayList<Long>();
        for (var line : Files.readAllLines(dir.resolve(ID + ".llm.jsonl"))) {
            var record = JsonUtil.fromJson(Map.class, line);
            if ("turn_commit".equals(record.get("kind"))) committed.add(((Number) record.get("event_seq")).longValue());
        }
        assertEquals(ends, committed);
    }

    @Test
    void failedTurnIsShownAsFailed() {
        var session = editors.create(ID);
        editors.prompt(session, "breaks", failure("provider said no"));
        editors.prompt(session, "works", text("fine"));
        session.recorder().close();

        var records = editors.shown(ID);
        assertEquals(List.of("breaks", "works"), questions(records));
        assertTrue(ofKind(records, TranscriptKinds.ERROR).stream().anyMatch(record -> Boolean.TRUE.equals(record.bool("terminal"))));
        assertEquals(1, ofKind(records, TranscriptKinds.TURN_COMPLETE).size());
    }

    @Test
    void errorOfTheRuntimeEndsTheTurnToo() {
        var session = editors.create(ID);
        assertThrows(AssertionError.class, () -> editors.prompt(session, "breaks", () -> {
            throw new AssertionError("boom");
        }));
        editors.prompt(session, "works", text("fine"));
        session.recorder().close();

        var records = editors.shown(ID);
        assertEquals(1, ofKind(records, TranscriptKinds.ERROR).stream().filter(record -> Boolean.TRUE.equals(record.bool("terminal"))).count());
        assertEquals(1, ofKind(records, TranscriptKinds.TURN_COMPLETE).size());
    }

    @Test
    void turnLimitIsNotAFailure() {
        var session = editors.create(ID);
        editors.prompt(session, "never ends", call("call-1"), call("call-2"), call("call-3"), call("call-4"), call("call-5"), call("call-6"));
        session.recorder().close();

        var records = editors.shown(ID);
        assertEquals(Boolean.TRUE, ofKind(records, TranscriptKinds.TURN_COMPLETE).getFirst().bool("max_turns_reached"));
        assertEquals(List.of(), ofKind(records, TranscriptKinds.ERROR));
    }

    @Test
    void approvalIsRecordedWithTheAnswerOfTheUser() {
        var session = editors.createAsking(ID);
        Mockito.when(editors.editor.askPermission(Mockito.anyString())).thenReturn(Boolean.TRUE, Boolean.FALSE);
        editors.prompt(session, "look", call("call-1"), text("found it"));
        editors.prompt(session, "look again", call("call-2"), text("not reached"));
        session.recorder().close();

        var records = editors.shown(ID);
        assertEquals(List.of(ApprovalDecision.APPROVE.name(), ApprovalDecision.DENY.name()), ofKind(records, TranscriptKinds.TOOL_APPROVAL).stream()
                .map(record -> record.text("decision")).filter(decision -> decision != null).toList());
        assertEquals(List.of("look", "look"), ofKind(records, TranscriptKinds.TOOL_START).stream().map(record -> record.text("toolName")).toList());
    }

    @Test
    void closingTheEditorCutsTheTurnOffInsteadOfStoppingIt() throws InterruptedException {
        var session = editors.create(ID);
        var asking = new CountDownLatch(1);
        var turn = Thread.ofVirtual().start(() -> editors.prompt(session, "still running", () -> {
            asking.countDown();
            pause(10_000);
            throw new IllegalStateException("connection closed");
        }));
        assertTrue(asking.await(10, TimeUnit.SECONDS));
        session.recorder().interruptForClose();
        turn.join();
        session.recorder().close();

        var ends = ofKind(editors.shown(ID), TranscriptKinds.TURN_COMPLETE);
        assertEquals(1, ends.size());
        assertEquals(Boolean.TRUE, ends.getFirst().bool("interrupted"));
    }

    @Test
    void stopBeforeTheEditorClosesStaysAStop() {
        var session = editors.create(ID);
        editors.prompt(session, "done", text("earlier answer"));
        session.agent().resetCancellation();
        session.recorder().beginTurn("stop me");
        session.agent().cancel();
        session.recorder().close();

        var end = ofKind(editors.shown(ID), TranscriptKinds.TURN_COMPLETE).getLast();
        assertEquals(Boolean.TRUE, end.bool("cancelled"));
        assertNotEquals(Boolean.TRUE, end.bool("interrupted"));
        assertEquals("", end.text("output"));
    }

    @Test
    void killedEditorKeepsItsLastQuestion() {
        var session = editors.create(ID);
        editors.prompt(session, "done", text("a"));
        // what the files hold while the model is still answering is all that a killed process leaves
        editors.prompt(session, "cut off", () -> {
            copyFiles(killed);
            return text("nobody saw this").get();
        });
        var next = new EditorSessions(killed);

        var reopened = next.load(ID);
        assertEquals(List.of("done", "cut off"), asked(reopened.agent()));
        reopened.recorder().close();
        var records = next.shown(ID);
        assertEquals(List.of("done", "cut off"), questions(records));
        assertEquals(Boolean.TRUE, ofKind(records, TranscriptKinds.TURN_COMPLETE).getLast().bool("interrupted"));
    }

    @Test
    void unwritableTranscriptDoesNotStopThePrompt() throws IOException {
        Files.createDirectory(dir.resolve(ID + ".events.jsonl"));
        var session = editors.create(ID);
        editors.prompt(session, "question", text("answer"));
        session.recorder().close();

        assertEquals("answer", session.agent().getOutput());
        assertEquals(List.of("question"), asked(editors.load(ID).agent()));
    }

    private void pause(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private void copyFiles(Path target) {
        try (var files = Files.list(dir)) {
            for (var file : files.toList()) Files.copy(file, target.resolve(file.getFileName()));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
