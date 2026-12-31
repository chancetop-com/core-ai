package ai.core.tool.tools;

import ai.core.agent.ExecutionContext;
import ai.core.agent.budget.BudgetClass;
import ai.core.session.BackgroundTaskManager;
import ai.core.session.SessionCommandQueue;
import ai.core.tool.subagent.SubagentOutputSink;
import core.framework.json.JSON;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * @author stephen
 */
class ShellCommandToolTest {
    private ShellCommandTool tool;
    private ExecutionContext ctx;

    @TempDir
    Path dir;

    @BeforeEach
    void setUp() {
        tool = ShellCommandTool.builder().build();
        ctx = ExecutionContext.builder()
                .customVariable("workspace", dir.toString())
                .build();
    }

    @Test
    void shouldBuildCorrectly() {
        assertNotNull(tool);
        assertEquals("run_bash_command", tool.getName());
        assertNotNull(tool.getDescription());
        assertNotNull(tool.getParameters());
    }

    @Test
    void shouldListDirectory() throws IOException {
        write("test1.txt", "content");
        write("test2.txt", "content");
        write("readme.md", "content");

        var result = shell(Map.of("command", "ls"));

        assertTrue(result.contains("test1.txt"));
        assertTrue(result.contains("test2.txt"));
        assertTrue(result.contains("readme.md"));
    }

    @Test
    void shouldReturnErrorForInvalidWorkspace() {
        var nonExistentDir = dir.resolve("non_existent").toString();
        var localCtx = ExecutionContext.builder()
                .customVariable("workspace", nonExistentDir)
                .build();

        var result = tool.execute(JSON.toJSON(Map.of("command", "ls")), localCtx).getResult();

        assertTrue(result.contains("Error") && result.contains("does not exist"));
    }

    @Test
    void shouldHandleEmptyOutput() {
        var command = isWindows()
                ? "cmd /c type nul > test_empty.txt"
                : "touch test_empty.txt";

        var result = shell(Map.of("command", command));

        assertTrue(result.isEmpty() || result.isBlank());
    }

    @Test
    void shouldExecuteScriptFile() throws IOException {
        var scriptContent = isWindows()
                ? "@echo off\necho HelloFromScriptFile"
                : "#!/bin/bash\necho 'HelloFromScriptFile'";
        var scriptExt = isWindows() ? ".bat" : ".sh";
        var scriptFile = dir.resolve("test_script" + scriptExt);
        Files.writeString(scriptFile, scriptContent);

        if (!isWindows()) {
            scriptFile.toFile().setExecutable(true);
        }

        Path scriptFileName = scriptFile.getFileName();
        var result = shell(Map.of("command", "./" + (scriptFileName != null ? scriptFileName.toString() : scriptFile.toString())));

        assertTrue(result.contains("HelloFromScriptFile"));
    }

    @Test
    void shouldShowFilesWithSpacesInNames() throws IOException {
        write("file with spaces.txt", "content");

        var command = isWindows() ? "dir" : "ls -la";
        var result = shell(Map.of("command", command));

        assertTrue(result.contains("with spaces") || result.contains("file"));
    }

    @Test
    void shouldReportCommandError() {
        var result = shell(Map.of("command", "ls /nonexistent/path/no/such/file"));

        assertTrue(result.contains("exited with code") || result.contains("No such file"));
    }

    @Test
    void shouldPreserveDoubleQuotesOnWindows() {
        assumeTrue(isWindows());

        assertEquals("hello world", shell(Map.of("command", "Write-Output \"hello world\"")));
        assertEquals("{\"a\":\"b c\"}", shell(Map.of("command", "Write-Output '{\"a\":\"b c\"}'")));
        assertEquals("a b", shell(Map.of("command", "$x = \"a b\"; Write-Output $x")));
        // a `\"` pair in the command must reach PowerShell as `\"`, not lose its quote
        assertEquals("{\"m\":\"say \\\"hi\\\"\"}", shell(Map.of("command", "Write-Output '{\"m\":\"say \\\"hi\\\"\"}'")));
    }

    private String shell(Map<String, Object> args) {
        return tool.execute(JSON.toJSON(new HashMap<>(args)), ctx).getResult();
    }

    private void write(String relativePath, String content) throws IOException {
        var file = dir.resolve(relativePath);
        Path parent = file.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Files.writeString(file, content);
    }

    private boolean isWindows() {
        return System.getProperty("os.name").toLowerCase(java.util.Locale.ROOT).contains("win");
    }

    @Test
    void shouldBeConcurrencySafeForReadOnlyCommands() {
        assertTrue(tool.isConcurrencySafe(JSON.toJSON(Map.of("command", "ls -la"))));
        assertTrue(tool.isConcurrencySafe(JSON.toJSON(Map.of("command", "cat file.txt | grep foo"))));
        assertTrue(tool.isConcurrencySafe(JSON.toJSON(Map.of("command", "git status && git log"))));
        assertTrue(tool.isConcurrencySafe(JSON.toJSON(Map.of("command", "echo hello"))));
        assertTrue(tool.isConcurrencySafe(JSON.toJSON(Map.of("command", "pwd"))));
        assertTrue(tool.isConcurrencySafe(JSON.toJSON(Map.of("command", "find . -name '*.java'"))));
    }

    @Test
    void shouldNotBeConcurrencySafeForWriteCommands() {
        assertFalse(tool.isConcurrencySafe(JSON.toJSON(Map.of("command", "rm -rf /"))));
        assertFalse(tool.isConcurrencySafe(JSON.toJSON(Map.of("command", "echo hello > /tmp/x"))));
        assertFalse(tool.isConcurrencySafe(JSON.toJSON(Map.of("command", "sed -i 's/a/b/' file"))));
        assertFalse(tool.isConcurrencySafe(JSON.toJSON(Map.of("command", "rm file.txt"))));
        assertFalse(tool.isConcurrencySafe(JSON.toJSON(Map.of("command", "git push"))));
        assertFalse(tool.isConcurrencySafe(JSON.toJSON(Map.of("command", "mkdir newdir"))));
        assertFalse(tool.isConcurrencySafe(JSON.toJSON(Map.of("command", "echo $(rm -rf /)"))));
    }

    @Test
    void shouldNotBeConcurrencySafeForBlankOrMissingCommand() {
        assertFalse(tool.isConcurrencySafe(JSON.toJSON(Map.of("command", ""))));
        assertFalse(tool.isConcurrencySafe(JSON.toJSON(Map.of())));
    }

    @Test
    void shouldTreatDaemonAsCheapBudget() {
        var args = JSON.toJSON(Map.of("command", "sleep 60", "is_daemon", Boolean.TRUE));
        assertEquals(10_000L, tool.getRequestedTimeoutMs(args));
        var profile = tool.budgetProfile(args, ctx);
        assertEquals(BudgetClass.CHEAP, profile.budgetClass());
        assertEquals(10_000L, profile.requestedTimeoutMs());
    }

    @Test
    void shouldRejectDaemonWithoutTaskManager() {
        var result = tool.execute(JSON.toJSON(Map.of("command", "echo hi", "is_daemon", Boolean.TRUE)), ctx);
        assertTrue(result.isFailed());
        assertTrue(result.getResult().contains("daemon execution is unavailable"));
    }

    @Test
    void shouldReportEarlyExitSynchronouslyForDaemon() {
        tool.setDaemonStartupProbeMs(1_500L);
        var manager = new BackgroundTaskManager(new SessionCommandQueue(), TestStringSink::new, "s1", event -> { });
        var daemonCtx = ExecutionContext.builder()
                .customVariable("workspace", dir.toString())
                .taskManager(manager)
                .build();
        var command = isWindows() ? "Write-Output 'boom'; exit 1" : "echo boom; exit 1";

        var result = tool.execute(JSON.toJSON(Map.of("command", command, "is_daemon", Boolean.TRUE)), daemonCtx);

        assertTrue(result.isCompleted());
        assertFalse(result.isAsyncLaunched());
        assertTrue(result.getResult().contains("Command exited with code 1"));
        assertTrue(result.getResult().contains("boom"));
        assertFalse(manager.hasRunningDaemons());
    }

    @Test
    void shouldLaunchDaemonAndStreamOutputLiveAndCleanUpOnCancel() {
        tool.setDaemonStartupProbeMs(400L);
        var sinkHolder = new TestStringSink[1];
        var manager = new BackgroundTaskManager(new SessionCommandQueue(), taskId -> {
            sinkHolder[0] = new TestStringSink(taskId);
            return sinkHolder[0];
        }, "s1", event -> { });
        var daemonCtx = ExecutionContext.builder()
                .customVariable("workspace", dir.toString())
                .taskManager(manager)
                .build();
        var command = isWindows()
                ? "Write-Output 'DAEMON_READY'; Start-Sleep -Seconds 60"
                : "echo DAEMON_READY; sleep 60";

        var result = tool.execute(JSON.toJSON(Map.of(
                "command", command,
                "description", "Start test daemon",
                "is_daemon", Boolean.TRUE)), daemonCtx);

        try {
            assertTrue(result.isAsyncLaunched(), result.getResult());
            assertNotNull(result.getTaskId());
            assertTrue(result.getResult().contains("<task-type>daemon</task-type>"));
            assertTrue(result.getResult().contains("DAEMON_READY"));
            assertTrue(sinkHolder[0].content().contains("DAEMON_READY"));
            assertFalse(manager.hasRunningTasks());
            assertTrue(manager.hasRunningDaemons());
            assertTrue(manager.pollTask(result.getTaskId()).isPending());

            var cancelResult = manager.cancelTask(result.getTaskId());
            assertTrue(cancelResult.isCompleted());
            assertFalse(manager.hasRunningDaemons());
        } finally {
            manager.cancelAllDaemons();
        }
    }

    private static final class TestStringSink implements SubagentOutputSink {
        private final String taskId;
        private final StringBuilder buffer = new StringBuilder();

        private TestStringSink(String taskId) {
            this.taskId = taskId;
        }

        @Override
        public void write(String content) {
            synchronized (buffer) {
                buffer.append(content);
            }
        }

        String content() {
            synchronized (buffer) {
                return buffer.toString();
            }
        }

        @Override
        public String getReference() {
            return "memory://" + taskId;
        }

        @Override
        public void close() {
        }
    }
}
