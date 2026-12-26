package ai.core.cli.acp;

import ai.core.session.transcript.TranscriptKinds;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Stream;

import static ai.core.cli.acp.EditorSessions.answers;
import static ai.core.cli.acp.EditorSessions.asked;
import static ai.core.cli.acp.EditorSessions.ofKind;
import static ai.core.cli.acp.EditorSessions.questions;
import static ai.core.cli.acp.EditorSessions.text;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Sessions that were there before: from an editor that wrote no transcript, or taken over with /resume.
 *
 * @author xander
 */
class AcpOlderSessionTest {
    private static final String ID = "acp-test";
    private static final String COPY = "acp-copy";

    @TempDir
    Path dir;

    private EditorSessions editors;

    @BeforeEach
    void createEditors() {
        editors = new EditorSessions(dir);
    }

    @Test
    void keepsTheChatOfAnOlderEditor() {
        editors.olderEditorChat(ID, "old question");
        var session = editors.load(ID);
        editors.prompt(session, "new question", text("new answer"));
        assertTrue(editors.command(session, "/undo").startsWith("Undone"));
        editors.prompt(session, "newer question", text("newer answer"));
        session.recorder().close();

        assertChat(ID, "old question", "newer question");
        assertEquals(List.of("old question", "newer question"), asked(editors.load(ID).agent()));
    }

    @Test
    void olderStoppedTurnDoesNotRepeatTheNewQuestions() {
        editors.olderEditorChat(ID, "old question", "stopped back then", "last old question");
        assertNewQuestionsShowOnce("old question", "stopped back then", "last old question");
    }

    @Test
    void lookOfAnOlderDesktopDoesNotRepeatTheNewQuestions() {
        editors.olderEditorChat(ID, "old question", "stopped back then", "last old question");
        editors.olderDesktopLook(ID);
        assertNewQuestionsShowOnce("old question", "stopped back then", "last old question");
    }

    @Test
    void lookOfAnOlderDesktopDoesNotBringStoppedTurnsBackToTheModel() {
        editors.olderEditorChat(ID, "old question", "stopped back then", "stopped again", "last old question");
        editors.olderDesktopLook(ID);
        var session = editors.load(ID);
        assertEquals(List.of("old question", "last old question"), asked(session.agent()));
        stop(session, "stopped now");
        session.recorder().close();

        assertChat(ID, "old question", "stopped back then", "stopped again", "last old question", "stopped now");
    }

    @Test
    void compactionDoesNotRepeatTheNewQuestions() {
        editors.olderEditorChat(ID, "old 1", "old 2", "old 3", "old 4");
        editors.olderDesktopLook(ID);
        var session = editors.load(ID);
        compact(session);
        editors.prompt(session, "new 1", text("new answer 1"));
        editors.prompt(session, "new 2", text("new answer 2"));
        session.recorder().close();

        assertChat(ID, "old 1", "old 2", "old 3", "old 4", "new 1", "new 2");
    }

    @Test
    void undoIntoTheChatOfAnOlderEditorKeepsTheAnsweredTurnsBeforeIt() {
        editors.olderEditorChat(ID, "q1", "stopped", "q3", "q4");
        var session = editors.load(ID);
        assertTrue(editors.command(session, "/undo").startsWith("Undone"));
        session.recorder().close();
        assertChat(ID, "q1", "stopped", "q3");

        session = editors.load(ID);
        assertTrue(editors.command(session, "/undo").startsWith("Undone"));
        editors.prompt(session, "instead", text("new answer"));
        session.recorder().close();
        assertChat(ID, "q1", "stopped", "instead");
        assertEquals(List.of("q1", "instead"), asked(editors.load(ID).agent()));
    }

    @Test
    void undoSkipsTheStoppedTurnAtTheEndOfAnOlderChat() {
        editors.olderEditorChat(ID, "q1", "failed", "q2", "stopped last");
        var session = editors.load(ID);
        assertTrue(editors.command(session, "/undo").startsWith("Undone"));
        assertEquals(List.of("q1"), asked(session.agent()));
        session.recorder().close();

        assertChat(ID, "q1", "failed");
    }

    @Test
    void olderStoppedTurnIsShownAsStopped() {
        editors.olderEditorChat(ID, "q1", "stopped", "q3");
        editors.load(ID).recorder().close();

        assertEquals(Arrays.asList(null, Boolean.TRUE, null), ofKind(editors.shown(ID), TranscriptKinds.TURN_COMPLETE).stream()
                .map(record -> record.bool("cancelled")).toList());
    }

    @Test
    void undoAfterACompactionOfAnOlderChatRepeatsNothing() {
        editors.olderEditorChat(ID, "q1", "q2", "q3", "q4", "q5", "q6", "q7", "q8");
        var session = editors.load(ID);
        compact(session);
        assertTrue(editors.command(session, "/undo").startsWith("Undone"));
        session.recorder().close();

        assertChat(ID, "q1", "q2", "q3", "q4", "q5", "q6", "q7");
    }

    @Test
    void resumeCopiesTheOtherSession() {
        var source = editors.create("acp-source");
        editors.prompt(source, "from before", text("a"));
        source.recorder().close();

        var session = editors.create(ID);
        assertTrue(editors.command(session, "/resume acp-source").startsWith("Resumed session"));
        editors.prompt(session, "goes on", text("b"));
        assertTrue(editors.command(session, "/resume acp-source").contains("only works before the first message"));
        session.recorder().close();

        assertEquals(List.of("from before", "goes on"), questions(editors.shown(ID)));
        assertEquals(List.of("from before", "goes on"), asked(editors.load(ID).agent()));
        assertEquals(List.of("from before"), questions(editors.shown("acp-source")));
    }

    @Test
    void resumeKeepsTheLastAnswerOfAnOlderEditor() {
        editors.olderEditorChat(ID, "old question");
        var session = editors.create(COPY);
        assertTrue(editors.command(session, "/resume " + ID).startsWith("Resumed session"));
        editors.prompt(session, "goes on", text("new answer"));
        session.recorder().close();

        var records = editors.shown(COPY);
        assertEquals(List.of("old question", "goes on"), questions(records));
        assertEquals(List.of("answer to old question", "new answer"), answers(records));
    }

    @Test
    void undoRightAfterResumeKeepsTheAnswersBeforeIt() {
        editors.olderEditorChat(ID, "q1", "q2");
        assertUndoAfterResumeKeepsTheFirstAnswer();
    }

    @Test
    void undoRightAfterResumingAChatTheDesktopShowedKeepsTheAnswersBeforeIt() {
        editors.olderEditorChat(ID, "q1", "q2");
        editors.olderDesktopLook(ID);
        assertUndoAfterResumeKeepsTheFirstAnswer();
    }

    @Test
    void undoInACopyTakesTheTurnBehindTheOneThatWasStoppedThere() {
        editors.olderEditorChat(ID, "q1", "failed last");
        editors.load(ID).recorder().close();
        var session = editors.create(COPY);
        editors.command(session, "/resume " + ID);
        stop(session, "stopped in the copy");
        session.recorder().close();

        session = editors.load(COPY);
        assertEquals(List.of("q1", "failed last"), asked(session.agent()));
        assertTrue(editors.command(session, "/undo").startsWith("Undone"));
        session.recorder().close();
        assertChat(COPY, "q1");
    }

    @Test
    void copyShowsTheStoppedTurnTheModelStillKnows() {
        editors.olderEditorChat(ID, "q1", "stopped last");
        editors.load(ID).recorder().close();
        var session = editors.create(COPY);
        editors.command(session, "/resume " + ID);
        assertEquals(List.of("q1", "stopped last"), asked(session.agent()));
        session.recorder().close();

        assertChat(COPY, "q1", "stopped last");
    }

    @Test
    void resumeWorksInAReopenedSessionWithoutAConversation() {
        editors.olderEditorChat(ID, "old question");
        editors.create("acp-empty").recorder().close();
        var session = editors.load("acp-empty");
        assertFalse(Files.exists(dir.resolve("acp-empty.events.jsonl")));

        assertTrue(editors.command(session, "/resume " + ID).startsWith("Resumed session"));
    }

    @Test
    void failedResumeIsAnAnswerAndLeavesTheSessionUsable() throws IOException {
        editors.olderEditorChat(ID, "old question");
        var blocked = Files.createDirectory(dir.resolve(COPY + ".llm.jsonl"));
        var session = editors.create(COPY);
        assertTrue(editors.command(session, "/resume " + ID).startsWith("Failed to resume session"));
        Files.deleteIfExists(blocked);
        editors.prompt(session, "question", text("answer"));
        session.recorder().close();

        assertEquals(List.of("question"), questions(editors.shown(COPY)));
    }

    private void stop(AcpSession session, String question) {
        editors.prompt(session, question, () -> {
            session.prompts().stop();
            throw new IllegalStateException("cancelled");
        });
    }

    private void compact(AcpSession session) {
        var compacted = editors.command(session, "/compact", text("summary of the earlier turns"));
        assertTrue(compacted.startsWith("Compacted"), compacted);
    }

    private void assertChat(String id, String... expected) {
        assertEquals(List.of(expected), questions(editors.shown(id)));
        assertEquals(List.of(expected), questions(editors.shown(id)), "opening it again must not change it");
    }

    private void assertNewQuestionsShowOnce(String... old) {
        var session = editors.load(ID);
        editors.prompt(session, "new question", text("new answer"));
        editors.prompt(session, "newer question", text("newer answer"));
        session.recorder().close();

        assertChat(ID, Stream.concat(Stream.of(old), Stream.of("new question", "newer question")).toArray(String[]::new));
    }

    private void assertUndoAfterResumeKeepsTheFirstAnswer() {
        var session = editors.create(COPY);
        editors.command(session, "/resume " + ID);
        assertTrue(editors.command(session, "/undo").startsWith("Undone"));
        editors.prompt(session, "q3", text("a3"));
        session.recorder().close();

        var records = editors.shown(COPY);
        assertEquals(List.of("q1", "q3"), questions(records));
        assertEquals(List.of("answer to q1", "a3"), answers(records));
        assertEquals(2, ofKind(records, TranscriptKinds.TURN_COMPLETE).size());
    }
}
