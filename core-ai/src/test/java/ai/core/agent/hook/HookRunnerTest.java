package ai.core.agent.hook;

import ai.core.utils.JsonUtil;
import ai.core.utils.SystemUtil;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Cross-platform subprocess execution tests for {@link HookRunner}.
 *
 * @author Stephen
 */
class HookRunnerTest {

    static String javaScriptCommand(Path scriptFile) {
        var isWindows = SystemUtil.detectPlatform().isWindows();
        var javaBin = Path.of(System.getProperty("java.home"), "bin", isWindows ? "java.exe" : "java")
                .toAbsolutePath().toString();
        var scriptName = scriptFile.getFileName().toString();
        if (isWindows) {
            return "call \"" + javaBin + "\" " + scriptName;
        }
        return "\"" + javaBin + "\" \"" + scriptName + "\"";
    }

    @Test
    void deliversStdinJsonAndEnvironmentVariablesAndCapturesStdout(@TempDir Path workspace) throws IOException {
        var script = workspace.resolve("EchoStdinHook.java");
        Files.writeString(script, """
                import java.nio.charset.StandardCharsets;
                import java.nio.file.Files;
                import java.nio.file.Path;

                public class EchoStdinHook {
                    public static void main(String[] args) throws Exception {
                        String stdin = new String(System.in.readAllBytes(), StandardCharsets.UTF_8);
                        Files.writeString(Path.of("captured-stdin.json"), stdin, StandardCharsets.UTF_8);
                        String envVal = System.getenv("CORE_AI_TOOL_NAME");
                        System.out.println("{\\"decision\\":\\"allow\\",\\"additionalContext\\":\\"seen:" + envVal + "\\"}");
                    }
                }
                """, StandardCharsets.UTF_8);

        var runner = new HookRunner(workspace);
        var payload = JsonUtil.toJson(Map.of("event", "PreToolUse", "toolName", "edit_file"));
        var decision = runner.run(javaScriptCommand(script), payload, Map.of("CORE_AI_TOOL_NAME", "edit_file"), 15);

        assertTrue(decision.isAllowed());
        assertEquals(0, decision.exitCode());
        assertEquals("seen:edit_file", decision.additionalContext());
        var captured = Files.readString(workspace.resolve("captured-stdin.json"), StandardCharsets.UTF_8);
        assertEquals(Map.of("event", "PreToolUse", "toolName", "edit_file"), JsonUtil.toMap(captured));
    }

    @Test
    void capturesStderrAndBlocksOnExitCodeTwo(@TempDir Path workspace) {
        var command = SystemUtil.detectPlatform().isWindows()
                ? "echo blocked by policy 1>&2 & exit /b 2"
                : "echo 'blocked by policy' >&2; exit 2";

        var decision = new HookRunner(workspace).run(command, "{}", Map.of());

        assertTrue(decision.isBlocked());
        assertEquals(2, decision.exitCode());
        assertEquals("blocked by policy", decision.reason());
    }

    @Test
    void failsOpenOnNonTwoNonZeroExitCode(@TempDir Path workspace) {
        var command = SystemUtil.detectPlatform().isWindows()
                ? "echo script crash 1>&2 & exit /b 1"
                : "echo 'script crash' >&2; exit 1";

        var decision = new HookRunner(workspace).run(command, "{}", Map.of());

        assertTrue(decision.isAllowed());
        assertFalse(decision.timedOut());
        assertEquals(1, decision.exitCode());
    }

    @Test
    void enforcesTimeoutAndFailsOpen(@TempDir Path workspace) {
        var command = SystemUtil.detectPlatform().isWindows()
                ? "ping -n 6 127.0.0.1 >nul"
                : "sleep 5";

        var entry = HookEntry.of(command, null, 1);
        var decision = new HookRunner(workspace).run(entry, "{}", Map.of());

        assertTrue(decision.isAllowed());
        assertTrue(decision.timedOut());
    }
}
