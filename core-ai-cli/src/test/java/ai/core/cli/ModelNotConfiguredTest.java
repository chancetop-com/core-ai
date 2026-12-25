package ai.core.cli;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Runs the real entry point in a child JVM: the exit code, the redirected stdin and an empty user home
 * cannot be reproduced inside the test JVM.
 *
 * @author stephen
 */
class ModelNotConfiguredTest {
    @TempDir
    Path tempDir;

    @Test
    void promptWithoutModelAndTerminalExplainsTheSetupAndFails() throws IOException, InterruptedException {
        var home = Files.createDirectories(tempDir.resolve("home"));
        // An installed managed skill keeps the first start from downloading it.
        var skillDir = Files.createDirectories(home.resolve(".core-ai/skills/browser-use"));
        Files.writeString(skillDir.resolve("SKILL.md"), "placeholder");
        var workspace = Files.createDirectories(tempDir.resolve("workspace"));
        var stdin = Files.createFile(tempDir.resolve("stdin"));
        var stdout = tempDir.resolve("stdout");
        var stderr = tempDir.resolve("stderr");

        var process = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "--enable-native-access=ALL-UNNAMED", "-Duser.home=" + home,
                "-cp", System.getProperty("java.class.path"), "Main", "--prompt", "hi")
                .directory(workspace.toFile())
                .redirectInput(stdin.toFile())
                .redirectOutput(stdout.toFile())
                .redirectError(stderr.toFile())
                .start();
        try {
            assertTrue(process.waitFor(120, TimeUnit.SECONDS), "the CLI did not exit");
        } finally {
            process.destroyForcibly();
        }

        var error = Files.readString(stderr);
        assertEquals(1, process.exitValue(), error);
        assertTrue(error.contains("No model is configured"), error);
        assertTrue(error.contains(home.resolve(".core-ai").resolve("agent.properties").toString()), error);
        assertTrue(error.contains("core-ai-cli --login <server-url>"), error);
        assertFalse(error.contains("Exception"), error);
        assertFalse(error.contains("\tat "), error);
        var output = Files.readString(stdout);
        assertFalse(output.contains("Server URL"), output);
    }
}
