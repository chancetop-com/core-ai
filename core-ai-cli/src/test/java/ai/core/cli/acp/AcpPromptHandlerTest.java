package ai.core.cli.acp;

import ai.core.llm.domain.CompletionResponse;
import ai.core.session.transcript.TranscriptKinds;
import com.agentclientprotocol.sdk.spec.AcpSchema;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

import static ai.core.cli.acp.EditorSessions.asked;
import static ai.core.cli.acp.EditorSessions.failure;
import static ai.core.cli.acp.EditorSessions.ofKind;
import static ai.core.cli.acp.EditorSessions.questions;
import static ai.core.cli.acp.EditorSessions.text;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * How the editor's prompts run, are stopped and are taken back.
 *
 * @author xander
 */
@Timeout(60)
class AcpPromptHandlerTest {
    private static final String ID = "acp-test";
    private static final String STOP_NOTE = "<system-reminder>The user interrupted";

    @TempDir
    Path dir;

    private EditorSessions editors;

    @BeforeEach
    void createEditors() {
        editors = new EditorSessions(dir);
    }

    @Test
    void stopEndsATurnWhoseModelIsSilent() throws InterruptedException {
        var session = editors.create(ID);
        var silent = new SilentModel();
        var turn = Thread.ofVirtual().start(() -> editors.prompt(session, "stop me", silent));
        silent.awaitAsked();
        session.prompts().stop();
        turn.join();
        editors.prompt(session, "next", text("answer"));
        session.recorder().close();

        assertTrue(silent.brokenOff);
        var records = editors.shown(ID);
        assertEquals(List.of("stop me", "next"), questions(records));
        var stopped = ofKind(records, TranscriptKinds.TURN_COMPLETE).getFirst();
        assertEquals(Boolean.TRUE, stopped.bool("cancelled"));
        assertNotEquals(Boolean.TRUE, stopped.bool("interrupted"));
    }

    @Test
    void stopEndsACompactionAndLeavesTheConversation() throws InterruptedException {
        var session = editors.create(ID);
        for (var i = 1; i <= 4; i++) editors.prompt(session, "question " + i, text("answer " + i));
        var silent = new SilentModel();
        var reply = new AtomicReference<String>();
        var compaction = Thread.ofVirtual().start(() -> reply.set(editors.command(session, "/compact", silent)));
        silent.awaitAsked();
        session.prompts().stop();
        compaction.join();

        assertTrue(silent.brokenOff);
        assertEquals("Stopped. Nothing was compacted.", reply.get());
        editors.prompt(session, "question 5", text("answer 5"));
        session.recorder().close();
        var questions = List.of("question 1", "question 2", "question 3", "question 4", "question 5");
        assertEquals(questions, asked(session.agent()));
        assertEquals(questions, questions(editors.shown(ID)));
    }

    @Test
    void secondStopReachesThePromptThatWaits() throws InterruptedException {
        var session = editors.create(ID);
        var asked = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var first = Thread.ofVirtual().start(() -> editors.prompt(session, "slow to end", () -> {
            asked.countDown();
            awaitStubbornly(release);
            throw new IllegalStateException("stopped at last");
        }));
        assertTrue(asked.await(10, TimeUnit.SECONDS));
        session.prompts().stop();
        var response = new AtomicReference<AcpSchema.PromptResponse>();
        var second = Thread.ofVirtual().start(() -> response.set(editors.prompt(session, "changed my mind")));
        while (second.getState() != Thread.State.WAITING) Thread.onSpinWait();
        Thread.sleep(AcpPromptQueue.OUT_OF_ORDER.plusMillis(20));
        session.prompts().stop();
        release.countDown();
        first.join();
        second.join();
        session.recorder().close();

        assertEquals(AcpSchema.StopReason.CANCELLED, response.get().stopReason());
        assertEquals(List.of("slow to end"), questions(editors.shown(ID)));
    }

    @Test
    void noteAboutAStopStandsBeforeTheNextQuestion() throws InterruptedException {
        var session = editors.create(ID);
        var silent = new SilentModel();
        var first = Thread.ofVirtual().start(() -> editors.prompt(session, "stop me", silent));
        silent.awaitAsked();
        // a connection that takes its time to close keeps the stop busy after the turn has ended
        var closing = new CountDownLatch(1);
        session.agent().getCancellationToken().bindResource(() -> {
            closing.countDown();
            Thread.sleep(200);
        });
        var stop = Thread.ofVirtual().start(session.prompts()::stop);
        assertTrue(closing.await(10, TimeUnit.SECONDS));
        first.join();
        editors.prompt(session, "next", text("answer"));
        stop.join();

        var messages = session.agent().getMessages().stream().map(message -> String.valueOf(message.getTextContent())).toList();
        var note = messages.stream().filter(text -> text.startsWith(STOP_NOTE)).findFirst().orElseThrow();
        assertTrue(messages.indexOf(note) < messages.indexOf("next"), messages.toString());
        session.recorder().close();
    }

    @Test
    void stopBeforeTheFirstQuestionIsNoEarlierChat() throws IOException {
        var session = editors.create(ID);
        session.prompts().stop();
        editors.prompt(session, "first question", text("answer"));
        session.recorder().close();

        assertTrue(Files.readAllLines(dir.resolve(ID + ".events.jsonl")).getFirst().contains("\"projection_through\":0"));
        assertEquals(List.of("first question"), questions(editors.shown(ID)));
        var records = editors.shown(ID);
        assertTrue(records.stream().allMatch(record -> record.seq > 0), "nothing has to be guessed from the snapshot");
    }

    @Test
    void undoAfterAStopTakesBackTheStoppedTurnOnly() {
        var session = editors.create(ID);
        editors.prompt(session, "first", text("a"));
        editors.prompt(session, "second", text("b"));
        editors.prompt(session, "stop me", stopped(session));
        assertTrue(editors.command(session, "/undo").startsWith("Undone"));
        assertEquals(List.of("first", "second"), asked(session.agent()));
        assertTrue(editors.command(session, "/undo").startsWith("Undone"));
        editors.prompt(session, "next", text("c"));
        session.recorder().close();

        assertEquals(List.of("first", "next"), questions(editors.shown(ID)));
        assertEquals(List.of("first", "next"), asked(editors.load(ID).agent()));
    }

    @Test
    void undoAfterAStopThatCameTooLateTakesBackTheFinishedTurn() {
        var session = editors.create(ID);
        editors.prompt(session, "first", text("a"));
        editors.prompt(session, "second", text("b"));
        session.prompts().stop();
        assertTrue(editors.command(session, "/undo").startsWith("Undone"));
        editors.prompt(session, "next", text("c"));
        session.recorder().close();

        assertEquals(List.of("first", "next"), questions(editors.shown(ID)));
        assertEquals(List.of("first", "next"), asked(editors.load(ID).agent()));
    }

    @Test
    void undoOfAStoppedQuestionKeepsTheAnsweredOneWithTheSameText() {
        var session = editors.create(ID);
        for (var i = 1; i <= 4; i++) editors.prompt(session, "question " + i, text("answer " + i));
        editors.prompt(session, "go on", text("the finished work"));
        editors.prompt(session, "go on", stopped(session));
        var compacted = editors.command(session, "/compact", text("summary of the earlier turns"));
        assertTrue(compacted.startsWith("Compacted"), compacted);
        assertEquals("go on", asked(session.agent()).getLast());
        assertTrue(editors.command(session, "/undo").startsWith("Undone"));
        editors.prompt(session, "next", text("answer"));
        session.recorder().close();

        assertEquals(List.of("question 1", "question 2", "question 3", "question 4", "go on", "next"), questions(editors.shown(ID)));
    }

    @Test
    void chatStaysWhenTheOnlyAnsweredTurnIsTakenBack() {
        var session = editors.create(ID);
        editors.prompt(session, "stopped", stopped(session));
        editors.prompt(session, "typo", text("answer"));
        assertTrue(editors.command(session, "/undo").startsWith("Undone"));
        editors.prompt(session, "broke", failure("provider said no"));
        session.recorder().close();

        assertEquals(List.of("stopped", "broke"), questions(editors.shown(ID)));
        assertEquals(List.of("stopped", "broke"), questions(editors.shown(ID)));
    }

    private Supplier<CompletionResponse> stopped(AcpSession session) {
        return () -> {
            session.prompts().stop();
            throw new IllegalStateException("cancelled");
        };
    }

    /** Like a step that an interrupt does not end. */
    private void awaitStubbornly(CountDownLatch latch) {
        var released = false;
        while (!released) {
            try {
                released = latch.await(10, TimeUnit.SECONDS);
            } catch (InterruptedException ignored) {
                // keeps waiting
            }
        }
    }

    private static final class SilentModel implements Supplier<CompletionResponse> {
        private final CountDownLatch asked = new CountDownLatch(1);
        private volatile boolean brokenOff;

        @Override
        public CompletionResponse get() {
            asked.countDown();
            try {
                Thread.sleep(20_000);
            } catch (InterruptedException e) {
                brokenOff = true;
                Thread.currentThread().interrupt();
            }
            throw new IllegalStateException("connection closed");
        }

        void awaitAsked() throws InterruptedException {
            assertTrue(asked.await(10, TimeUnit.SECONDS));
        }
    }
}
