package ai.core.utils;

/**
 * Applies the read-only rules of the shell that will really run the command. The same text can be harmless in one
 * shell and not in another, so the rules of the other shell never decide; an unknown shell is never read-only.
 *
 * @author xander
 */
public final class ReadOnlyCommandChecker {
    public static boolean isReadOnly(String command) {
        return isReadOnly(command, ShellUtil.detectPreferredShellQuietly(SystemUtil.detectPlatform()));
    }

    static boolean isReadOnly(String command, String shell) {
        if (ShellUtil.isUnixShell(shell)) return BashReadOnlyChecker.isReadOnly(command);
        if (ShellUtil.isPowerShell(shell)) return PowershellReadOnlyChecker.isReadOnly(command);
        return false;
    }

    private ReadOnlyCommandChecker() {
    }
}
