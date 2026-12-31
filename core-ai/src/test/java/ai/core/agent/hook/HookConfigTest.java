package ai.core.agent.hook;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Unit tests for {@link HookConfig} parsing, command resolution, merging, and matcher matching.
 *
 * @author Stephen
 */
class HookConfigTest {

    @Test
    void parsesClaudeCodeEventsAndTimeoutsAndPreservesInlineCommands(@TempDir Path workspace) throws IOException {
        var script = workspace.resolve("hooks").resolve("check.sh");
        Files.createDirectories(script.getParent());
        Files.writeString(script, "echo ok", StandardCharsets.UTF_8);

        var json = """
                {
                  "hooks": {
                    "PreToolUse": [
                      {
                        "matcher": "edit_file|write_file",
                        "hooks": [
                          { "type": "command", "command": "echo checking tool", "timeout": 15 },
                          { "type": "command", "command": "./scripts/guard.sh --strict" },
                          { "type": "command", "command": "hooks/check.sh" }
                        ]
                      }
                    ],
                    "Stop": [
                      {
                        "hooks": [
                          { "type": "command", "command": "python3 verify.py", "timeout": 20 }
                        ]
                      }
                    ],
                    "PreCompact": [
                      {
                        "hooks": [
                          { "type": "command", "command": "echo pre-compact" }
                        ]
                      }
                    ],
                    "PostCompact": [
                      {
                        "hooks": [
                          { "type": "command", "command": "echo post-compact" }
                        ]
                      }
                    ]
                  }
                }
                """;

        var config = HookConfig.parse(json, workspace);

        var preToolHooks = config.getHooks(HookEvent.PRE_TOOL_USE);
        assertEquals(3, preToolHooks.size());
        assertEquals("echo checking tool", preToolHooks.get(0).command());
        assertEquals(15, preToolHooks.get(0).timeoutSeconds());
        assertEquals("edit_file|write_file", preToolHooks.get(0).matcher());
        var expectedRelative = workspace.resolve("scripts").resolve("guard.sh").normalize().toAbsolutePath().toString();
        assertTrue(preToolHooks.get(1).command().contains(expectedRelative));
        assertTrue(preToolHooks.get(1).command().endsWith(" --strict"));
        assertEquals(script.normalize().toAbsolutePath().toString(), preToolHooks.get(2).command());

        var stopHooks = config.getHooks(HookEvent.STOP);
        assertEquals(1, stopHooks.size());
        assertEquals("python3 verify.py", stopHooks.getFirst().command());
        assertEquals(20, stopHooks.getFirst().timeoutSeconds());

        assertTrue(config.hasHooks(HookEvent.PRE_COMPACT));
        assertTrue(config.hasHooks(HookEvent.POST_COMPACT));
    }

    @Test
    void loadsFromWorkspaceDotCoreAiHooksJson(@TempDir Path workspace) throws IOException {
        var hooksFile = workspace.resolve(".core-ai").resolve("hooks.json");
        Files.createDirectories(hooksFile.getParent());
        Files.writeString(hooksFile, """
                {
                  "hooks": {
                    "SessionStart": [
                      { "hooks": [{ "type": "command", "command": "echo session-ready" }] }
                    ]
                  }
                }
                """, StandardCharsets.UTF_8);

        var config = HookConfig.load(workspace);

        assertFalse(config.isEmpty());
        assertEquals(1, config.getHooks(HookEvent.SESSION_START).size());
        assertEquals("echo session-ready", config.getHooks(HookEvent.SESSION_START).getFirst().command());
    }

    @Test
    void resolvesHomeAbsoluteAndRelativePathsWithoutCorruptingShellCommands(@TempDir Path workspace) {
        assertEquals("echo hello world", HookConfig.resolveCommand("echo hello world", workspace));
        assertEquals("python3 check.py --fast", HookConfig.resolveCommand("python3 check.py --fast", workspace));
        assertEquals("true", HookConfig.resolveCommand("true", workspace));
        assertEquals("/usr/local/bin/hook.sh", HookConfig.resolveCommand("/usr/local/bin/hook.sh", workspace));
        assertEquals(System.getProperty("user.home") + "/bin/hook.sh", HookConfig.resolveCommand("~/bin/hook.sh", workspace));
        assertEquals(workspace.resolve("a/b.sh").normalize().toAbsolutePath().toString(),
                HookConfig.resolveCommand("./a/b.sh", workspace));
        assertEquals(workspace.resolve("../shared.sh").normalize().toAbsolutePath().toString(),
                HookConfig.resolveCommand("../shared.sh", workspace));
    }

    @Test
    void mergesSourcesWithDeduplicationAndOverride() throws IOException {
        var first = HookConfig.parse("""
                {
                  "hooks": {
                    "PreToolUse": [
                      { "matcher": "read_file", "hooks": [{ "command": "echo check", "timeout": 5 }] }
                    ]
                  }
                }
                """, null, null);
        var second = HookConfig.parse("""
                {
                  "hooks": {
                    "PreToolUse": [
                      { "matcher": "edit_file|write_file", "hooks": [{ "command": "echo check", "timeout": 12 }] },
                      { "matcher": "shell", "hooks": [{ "command": "echo shell-check" }] }
                    ]
                  }
                }
                """, null, null);

        var merged = HookConfig.merge(List.of(first, second));
        var hooks = merged.getHooks(HookEvent.PRE_TOOL_USE);

        assertEquals(2, hooks.size());
        assertEquals("edit_file|write_file", hooks.get(0).matcher());
        assertEquals(12, hooks.get(0).timeoutSeconds());
        assertEquals("echo shell-check", hooks.get(1).command());
    }

    @Test
    void matchesEmptyWildcardSubstringAlternationAndRegex() {
        assertTrue(HookEntry.of("cmd", null).matches("anything"));
        assertTrue(HookEntry.of("cmd", "").matches("anything"));
        assertTrue(HookEntry.of("cmd", "*").matches("anything"));

        var substring = HookEntry.of("cmd", "edit_file");
        assertTrue(substring.matches("edit_file"));
        assertTrue(substring.matches("custom_edit_file"));
        assertFalse(substring.matches("read_file"));

        var alternation = HookEntry.of("cmd", "edit_file|write_file");
        assertTrue(alternation.matches("edit_file"));
        assertTrue(alternation.matches("write_file"));
        assertFalse(alternation.matches("read_file"));

        var anchoredRegex = HookEntry.of("cmd", "^edit_.*$");
        assertTrue(anchoredRegex.matches("edit_file"));
        assertFalse(anchoredRegex.matches("my_edit_file"));

        var invalidRegex = HookEntry.of("cmd", "[broken");
        assertTrue(invalidRegex.matches("[broken"));
        assertFalse(invalidRegex.matches("other"));
    }
}
