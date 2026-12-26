package ai.core.utils;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * @author xander
 */
class ReadOnlyCommandCheckerTest {
    @Test
    void unixShellsUseOnlyTheBashRules() {
        for (var shell : List.of("bash", "zsh", "sh")) {
            assertTrue(ReadOnlyCommandChecker.isReadOnly("head -5 a.txt", shell), shell);
            assertFalse(ReadOnlyCommandChecker.isReadOnly("Get-ChildItem", shell), shell);
            assertFalse(ReadOnlyCommandChecker.isReadOnly("gc $x", shell), shell);
        }
    }

    @Test
    void powershellUsesOnlyThePowershellRules() {
        for (var shell : List.of("pwsh.exe", "powershell.exe")) {
            assertTrue(ReadOnlyCommandChecker.isReadOnly("Get-ChildItem", shell), shell);
            assertFalse(ReadOnlyCommandChecker.isReadOnly("head -5 a.txt", shell), shell);
            assertFalse(ReadOnlyCommandChecker.isReadOnly("tree \\\"; Remove-Item a.txt; \\\"", shell), shell);
        }
    }

    @Test
    void otherShellsAreNeverReadOnly() {
        assertFalse(ReadOnlyCommandChecker.isReadOnly("ls", "cmd.exe"));
        assertFalse(ReadOnlyCommandChecker.isReadOnly("ls", null));
    }
}
