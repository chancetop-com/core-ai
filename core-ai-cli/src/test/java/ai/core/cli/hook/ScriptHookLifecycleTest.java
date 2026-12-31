package ai.core.cli.hook;

import ai.core.agent.ExecutionContext;
import ai.core.llm.domain.FunctionCall;
import ai.core.tool.ToolCallResult;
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
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tests {@link ScriptHookLifecycle} and {@link ScriptHookRunner} delegation to the core hook engine.
 *
 * @author Stephen
 */
class ScriptHookLifecycleTest {

    @Test
    void interceptsBlockedToolAndRunsSessionStartHooks(@TempDir Path workspace) throws IOException {
        var blockCmd = SystemUtil.detectPlatform().isWindows()
                ? "echo cli hook denied 1>&2 & exit /b 2"
                : "echo 'cli hook denied' >&2; exit 2";
        var hooksFile = workspace.resolve(".core-ai").resolve("hooks.json");
        Files.createDirectories(hooksFile.getParent());
        Files.writeString(hooksFile, """
                {
                  "hooks": {
                    "SessionStart": [
                      { "hooks": [{ "type": "command", "command": "echo cli-session-banner" }] }
                    ],
                    "PreToolUse": [
                      { "matcher": "shell_command", "hooks": [{ "type": "command", "command": "%s" }] }
                    ]
                  }
                }
                """.formatted(blockCmd.replace("\\", "\\\\").replace("\"", "\\\"")), StandardCharsets.UTF_8);

        var config = HookConfig.load(workspace, null);
        var runner = new ScriptHookRunner(workspace);
        var lifecycle = new ScriptHookLifecycle(config, runner);

        assertFalse(lifecycle.inheritInSubagent());
        assertEquals("cli-session-banner", lifecycle.runSessionStartHooks());

        ToolCallResult blocked = lifecycle.interceptTool(
                FunctionCall.of("c1", "function", "shell_command", "{\"command\":\"rm -rf\"}"),
                ExecutionContext.empty());
        assertNotNull(blocked);
        assertTrue(blocked.isFailed());
        assertEquals("[HOOK_BLOCKED] cli hook denied", blocked.getResult());
    }

    @Test
    void scriptHookRunnerTwoArgRunReturnsPlainStdout(@TempDir Path workspace) {
        var output = new ScriptHookRunner(workspace).run("echo hello-cli-hook", Map.of());
        assertEquals("hello-cli-hook", output);
    }
}
