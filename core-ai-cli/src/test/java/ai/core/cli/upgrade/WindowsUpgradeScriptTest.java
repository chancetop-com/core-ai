package ai.core.cli.upgrade;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Runs the generated core-ai-upgrade.ps1 against a stand-in binary: a copy of cmd.exe, which holds
 * its own image locked while it runs and therefore forces the script into the rename-aside path.
 *
 * @author stephen
 */
@EnabledOnOs(OS.WINDOWS)
class WindowsUpgradeScriptTest {

    private static final String BINARY_NAME = "core-ai-cli.exe";
    private static final String SCRIPT_NAME = "core-ai-upgrade.ps1";
    private static final String NEW_CONTENT = "new-version";
    private static final int STATUS_DLL_INIT_FAILED = 0xC0000142;
    private static final int START_ATTEMPTS = 3;

    @TempDir
    Path tempDir;

    private final List<Process> started = new ArrayList<>();

    @AfterEach
    void stopStartedProcesses() {
        for (Process process : started) {
            kill(process);
        }
    }

    @Test
    void replacesBinaryAfterCliExits() throws Exception {
        Path binary = fakeCli();
        Path newFile = pendingFile(binary);
        Process cli = startFakeCli(binary, 4);

        int exitCode = runUpgradeScript(binary, newFile, cli.pid());

        assertEquals(0, exitCode, "the upgrade script should exit cleanly");
        assertEquals(NEW_CONTENT, Files.readString(binary));
        assertFalse(Files.exists(newFile));
        assertFalse(Files.exists(scriptFile(binary)));
        assertFalse(Files.exists(backupFile(binary)));
    }

    @Test
    void replacesBinaryWhileAnotherInstanceKeepsRunning() throws Exception {
        Path binary = fakeCli();
        long originalSize = Files.size(binary);
        Path newFile = pendingFile(binary);
        Process other = startFakeCli(binary, 120);
        Process cli = startFakeCli(binary, 4);

        int exitCode = runUpgradeScript(binary, newFile, cli.pid());

        assertEquals(0, exitCode, "the upgrade script should exit cleanly");
        assertEquals(NEW_CONTENT, Files.readString(binary));
        assertTrue(Files.exists(backupFile(binary)), "the locked binary should have been renamed aside");
        assertEquals(originalSize, Files.size(backupFile(binary)));

        kill(other);
        awaitBackupRemoval(binary);
    }

    @Test
    void replacesBinaryWhenTheOldBackupIsStillLocked() throws Exception {
        Path binary = fakeCli();
        Path backup = backupFile(binary);
        Files.copy(Path.of(System.getenv("ComSpec")), backup, StandardCopyOption.REPLACE_EXISTING);
        long backupSize = Files.size(backup);
        Path newFile = pendingFile(binary);
        Process backupHolder = startFakeCli(backup, 120);
        Process holder = startFakeCli(binary, 120);

        int exitCode = runUpgradeScript(binary, newFile, 0);

        assertEquals(0, exitCode, "the upgrade script should exit cleanly");
        assertEquals(NEW_CONTENT, Files.readString(binary));
        assertEquals(backupSize, Files.size(backup), "the locked backup must be left alone");
        assertEquals(2, backupFiles(binary).size(), "the displaced binary should get a timestamped backup name");
        assertFalse(Files.exists(newFile));
        assertFalse(Files.exists(scriptFile(binary)));

        kill(backupHolder);
        kill(holder);
        awaitBackupRemoval(binary);
    }

    @Test
    void exitsWithoutTouchingAnythingWhenNoUpgradeIsPending() throws Exception {
        Path binary = fakeCli();
        long originalSize = Files.size(binary);
        Path newFile = binary.resolveSibling(BINARY_NAME + ".new");

        int exitCode = runUpgradeScript(binary, newFile, 0);

        assertEquals(0, exitCode, "the upgrade script should exit cleanly");
        assertEquals(originalSize, Files.size(binary));
    }

    private Path fakeCli() throws Exception {
        Path binary = tempDir.resolve(BINARY_NAME);
        Files.copy(Path.of(System.getenv("ComSpec")), binary, StandardCopyOption.REPLACE_EXISTING);
        return binary;
    }

    private Path pendingFile(Path binary) throws Exception {
        Path newFile = binary.resolveSibling(BINARY_NAME + ".new");
        Files.writeString(newFile, NEW_CONTENT);
        return newFile;
    }

    private Path scriptFile(Path binary) {
        return binary.resolveSibling(SCRIPT_NAME);
    }

    private Path backupFile(Path binary) {
        return binary.resolveSibling(BINARY_NAME + ".old");
    }

    private Process startFakeCli(Path binary, int seconds) throws Exception {
        return start(new ProcessBuilder(binary.toString(), "/c", "ping -n " + seconds + " 127.0.0.1")
                .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                .redirectError(ProcessBuilder.Redirect.DISCARD));
    }

    private int runUpgradeScript(Path binary, Path newFile, long cliPid) throws Exception {
        Path script = scriptFile(binary);
        Files.writeString(script, UpgradeDownloader.buildWindowsUpgradeScript(newFile, binary, script, cliPid));
        Process process = start(new ProcessBuilder("powershell.exe", "-NoProfile", "-ExecutionPolicy", "Bypass", "-File", script.toString())
                .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                .redirectError(ProcessBuilder.Redirect.DISCARD));
        assertTrue(process.waitFor(90, TimeUnit.SECONDS), "upgrade script did not finish");
        return process.exitValue();
    }

    /**
     * A hosted Windows runner occasionally fails to initialize the DLLs of a new process
     * (STATUS_DLL_INIT_FAILED) while it is short of memory. Nothing of the process ran, so it is
     * started again rather than read as the exit code of the script or of the stand-in binary.
     */
    private Process start(ProcessBuilder builder) throws Exception {
        for (int attempt = 1; ; attempt++) {
            Process process = builder.start();
            started.add(process);
            boolean dllInitFailed = process.waitFor(500, TimeUnit.MILLISECONDS)
                    && process.exitValue() == STATUS_DLL_INIT_FAILED;
            if (!dllInitFailed || attempt == START_ATTEMPTS) {
                return process;
            }
        }
    }

    private void awaitBackupRemoval(Path binary) throws Exception {
        for (int i = 0; i < 100 && !backupFiles(binary).isEmpty(); i++) {
            UpgradeDownloader.cleanupReplacedBinaries(binary);
            Thread.sleep(100);
        }
        assertTrue(backupFiles(binary).isEmpty(), "replaced binaries were not cleaned up");
    }

    private List<Path> backupFiles(Path binary) throws IOException {
        try (var files = Files.list(binary.getParent())) {
            return files.filter(this::isBackupFile).toList();
        }
    }

    private boolean isBackupFile(Path path) {
        Path name = path.getFileName();
        return name != null && name.toString().startsWith(BINARY_NAME + ".old");
    }

    private void kill(Process process) {
        process.descendants().forEach(ProcessHandle::destroyForcibly);
        process.destroyForcibly();
        try {
            process.waitFor(10, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
