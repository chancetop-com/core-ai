package ai.core.cli.ui;

import ai.core.api.server.session.ApprovalDecision;
import ai.core.api.server.session.ToolApprovalRequestEvent;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * @author xander
 */
class ApprovalQuestionTest {
    private static ApprovalQuestion question(String toolName, String arguments, String taskId, String taskName) {
        var event = ToolApprovalRequestEvent.of("s1", "c1", toolName, arguments, toolName + "(x)");
        event.taskId = taskId;
        event.taskName = taskName;
        return ApprovalQuestion.of(event);
    }

    @Test
    void namesTheSubagentAndShowsTheWholeCommand() {
        var command = "echo " + "x".repeat(500) + " && rm -rf build";
        var headline = question("run_bash_command", "{\"command\":\"" + command + "\"}", "sa-1", "lint module A").headline();

        assertTrue(headline.startsWith("Subagent \"lint module A\" asks to run: Bash("));
        assertTrue(headline.contains("rm -rf build"), "the end of a long command must stay visible");
    }

    @Test
    void fallsBackToTheTaskId() {
        assertTrue(question("web_probe", "{}", "sa-1", " ").headline().startsWith("Subagent \"sa-1\""));
        assertTrue(question("web_probe", "{}", null, null).headline().startsWith("Approval needed: "));
    }

    @Test
    void terminalControlCharactersCannotHideACommand() {
        var headline = question("run_bash_command", "{\"command\":\"rm -rf build\\r\\u001b[2Kls\"}", "sa-1", "job").headline();

        assertFalse(headline.chars().anyMatch(c -> c == '\r' || c == 0x1B));
        assertTrue(headline.contains("rm -rf build"));
    }

    @Test
    void neitherHeadlineNorOptionsCarryHiddenCharacters() {
        var command = "rm -rf build \u009B2K\u202E\u001B[1A";
        var question = new ApprovalQuestion("run_bash_command", "{\"command\":\"" + command.replace("\u001B", "\\u001b") + "\"}",
                "run_bash_command(" + command + ")", "job\u001B[2K");
        var shown = question.headline() + String.join("", question.options());

        assertTrue(shown.contains("rm -rf build"));
        assertFalse(shown.chars().anyMatch(c -> Character.isISOControl(c) && c != '\n' || Character.getType(c) == Character.FORMAT), shown);
    }

    @Test
    void mapsEveryOptionToItsDecision() {
        var shell = question("run_bash_command", "{}", null, null);
        assertEquals("[APPROVE, APPROVE_ALWAYS, DENY, DENY_ALWAYS]", decisions(shell));
        var edit = question("edit_file", "{}", null, null);
        assertEquals("[APPROVE, APPROVE_SESSION, DENY]", decisions(edit));
        assertEquals(ApprovalDecision.DENY, shell.decision(-1));
    }

    @Test
    void editorPermissionTextNamesTheSubagent() {
        assertEquals("Allow tool for subagent \"job\": web_probe? Arguments: {}", question("web_probe", "{}", "sa-1", "job").permissionText());
        assertEquals("Allow tool: web_probe? Arguments: {}", question("web_probe", "{}", null, null).permissionText());
    }

    @Test
    void oneShotRunWithSilentStdinIsDeniedInsteadOfHanging() throws Exception {
        try (var silent = new PipedInputStream(new PipedOutputStream())) {
            assertEquals(ApprovalDecision.DENY, askInOneShotRun(silent));
        }
    }

    @Test
    void oneShotRunWithoutStdinIsDenied() throws Exception {
        assertEquals(ApprovalDecision.DENY, askInOneShotRun(InputStream.nullInputStream()));
    }

    @Test
    void oneShotRunTakesAnAnswerPipedInAdvance() throws Exception {
        assertEquals(ApprovalDecision.APPROVE, askInOneShotRun(new ByteArrayInputStream("1\n".getBytes(StandardCharsets.UTF_8))));
    }

    @Test
    void refusalSaysWhyAndWhatToDo() {
        var screen = new StringWriter();
        question("run_bash_command", "{}", "sa-1", "job").denyUnanswered(new PrintWriter(screen, true));

        assertTrue(screen.toString().contains("Denied run_bash_command: this run is not in a terminal, so nobody can answer."));
        assertTrue(screen.toString().contains("--dangerously-skip-permissions"));
    }

    private ApprovalDecision askInOneShotRun(InputStream input) {
        InputStream stdin = System.in;
        try {
            System.setIn(input);
            var ui = new TerminalUI();
            ui.setPromptMode(true);
            return assertTimeoutPreemptively(Duration.ofSeconds(10),
                    () -> ui.askPermission(question("run_bash_command", "{\"command\":\"ls\"}", "sa-1", "job")));
        } finally {
            System.setIn(stdin);
        }
    }

    private String decisions(ApprovalQuestion question) {
        return IntStream.range(0, question.options().size()).mapToObj(question::decision).toList().toString();
    }
}
