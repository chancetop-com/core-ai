package ai.core.cli.hook;

import ai.core.agent.hook.HookEvent;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Unit tests for CLI {@link HookConfig} delegation to the core hook configuration parser.
 *
 * @author Stephen
 */
class HookConfigTest {

    @Test
    void loadsWorkspaceHooksAndPreservesShellCommands(@TempDir Path workspace) throws IOException {
        var hooksFile = workspace.resolve(".core-ai").resolve("hooks.json");
        Files.createDirectories(hooksFile.getParent());
        Files.writeString(hooksFile, """
                {
                  "hooks": {
                    "PreToolUse": [
                      {
                        "matcher": "edit_file|write_file",
                        "hooks": [
                          { "type": "command", "command": "echo guard check", "timeout": 8 }
                        ]
                      }
                    ],
                    "Stop": [
                      {
                        "hooks": [
                          { "type": "command", "command": "echo verify stop" }
                        ]
                      }
                    ]
                  }
                }
                """, StandardCharsets.UTF_8);

        var config = HookConfig.load(workspace, null);

        assertFalse(config.isEmpty());
        assertTrue(config.hasHooks(HookEvent.PRE_TOOL_USE));
        assertTrue(config.hasHooks(HookEvent.STOP));
        var preTool = config.getHooks(HookEvent.PRE_TOOL_USE).getFirst();
        assertEquals("echo guard check", preTool.command());
        assertEquals(8, preTool.timeoutSeconds());
        assertTrue(preTool.matches("edit_file"));
        assertTrue(preTool.matches("write_file"));
        assertFalse(preTool.matches("read_file"));
    }

    @Test
    void parsesPluginScopedHooksWithRelativePathResolution(@TempDir Path pluginDir) throws IOException {
        var script = pluginDir.resolve("hooks").resolve("lint.sh");
        Files.createDirectories(script.getParent());
        Files.writeString(script, "echo lint", StandardCharsets.UTF_8);

        var config = HookConfig.parse("""
                {
                  "hooks": {
                    "PostToolUse": [
                      { "matcher": "edit_file", "hooks": [{ "command": "hooks/lint.sh" }] }
                    ]
                  }
                }
                """, pluginDir, "my-plugin");

        var entry = config.getHooks(HookEvent.POST_TOOL_USE).getFirst();
        assertEquals("my-plugin", entry.plugin());
        assertEquals(script.normalize().toAbsolutePath().toString(), entry.command());
    }
}
